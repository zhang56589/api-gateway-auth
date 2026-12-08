package com.example.gateway.auth;

import com.example.gateway.common.ApiResponse;
import com.example.gateway.common.GatewayException;
import com.example.gateway.config.JwtProperties;
import io.jsonwebtoken.Claims;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * 认证 Controller：登录 / 刷新 / 登出。
 *
 * <p>注意：网关底层是 WebFlux 响应式栈，所以所有接口返回 {@code Mono<ApiResponse<?>>}。</p>
 */
@RestController
@RequestMapping("/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final UserMapper userMapper;
    private final JwtService jwtService;
    private final TokenBlacklist blacklist;
    private final JwtProperties jwtProperties;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder(12);

    public AuthController(UserMapper userMapper,
                          JwtService jwtService,
                          TokenBlacklist blacklist,
                          JwtProperties jwtProperties) {
        this.userMapper = userMapper;
        this.jwtService = jwtService;
        this.blacklist = blacklist;
        this.jwtProperties = jwtProperties;
    }

    /**
     * 登录：校验用户名密码（BCrypt），签发 Access + Refresh Token。
     */
    @PostMapping("/login")
    public Mono<ApiResponse<TokenResponse>> login(@RequestBody LoginRequest req) {
        return Mono.fromCallable(() -> {
            if (req == null || req.username() == null || req.password() == null) {
                throw new GatewayException(ApiResponse.UNAUTHORIZED, "Username or password is empty");
            }
            User user = userMapper.selectOne(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<User>()
                            .eq("username", req.username())
            );
            if (user == null) {
                throw new GatewayException(ApiResponse.UNAUTHORIZED, "Invalid username or password");
            }
            if (user.getStatus() != null && user.getStatus() == 1) {
                throw new GatewayException(ApiResponse.FORBIDDEN, "Account is disabled");
            }
            // BCrypt 校验密码
            if (!passwordEncoder.matches(req.password(), user.getPasswordHash())) {
                throw new GatewayException(ApiResponse.UNAUTHORIZED, "Invalid username or password");
            }

            List<String> roles = userMapper.selectRolesByUserId(user.getId());
            String accessToken = jwtService.issueAccessToken(
                    String.valueOf(user.getId()), user.getUsername(), roles);
            String refreshToken = jwtService.issueRefreshToken(String.valueOf(user.getId()));

            log.info("[auth] login success user={}, roles={}", user.getUsername(), roles);

            TokenResponse body = new TokenResponse(
                    accessToken,
                    refreshToken,
                    jwtProperties.getAccessTtlSeconds(),
                    jwtProperties.getRefreshTtlSeconds(),
                    "Bearer",
                    user.getId(),
                    user.getUsername(),
                    roles
            );
            return ApiResponse.ok(body);
        }).onErrorResume(Mono::error);
    }

    /**
     * 刷新：用 Refresh Token 换发新 Access Token（可选同时轮换 Refresh Token）。
     */
    @PostMapping("/refresh")
    public Mono<ApiResponse<TokenResponse>> refresh(
            @RequestHeader(value = JwtConstants.AUTHORIZATION_HEADER, required = false) String authHeader,
            @RequestParam(value = "refreshToken", required = false) String refreshParam,
            @RequestBody(required = false) java.util.Map<String, String> body) {

        return Mono.fromCallable(() -> {
            String refreshToken = extractRefreshToken(authHeader, refreshParam, body);
            Claims claims;
            try {
                claims = jwtService.parse(refreshToken);
            } catch (JwtService.JwtValidationException ex) {
                throw new GatewayException(ApiResponse.UNAUTHORIZED, "Refresh token invalid");
            }
            if (!jwtService.isRefreshToken(claims)) {
                throw new GatewayException(ApiResponse.UNAUTHORIZED, "Not a refresh token");
            }
            String jti = claims.getId();
            if (blacklist.isBlacklisted(jti)) {
                throw new GatewayException(ApiResponse.UNAUTHORIZED, "Refresh token revoked");
            }
            String userId = claims.getSubject();
            Long uid = Long.parseLong(userId);
            User user = userMapper.selectById(uid);
            if (user == null || (user.getStatus() != null && user.getStatus() == 1)) {
                throw new GatewayException(ApiResponse.UNAUTHORIZED, "User not found or disabled");
            }
            List<String> roles = userMapper.selectRolesByUserId(uid);
            String newAccess = jwtService.issueAccessToken(userId, user.getUsername(), roles);
            String newRefresh = jwtService.issueRefreshToken(userId);

            // 旧 Refresh Token 入黑名单（TTL=剩余有效期），一次性使用
            blacklist.blacklistToken(refreshToken, jwtService);

            log.info("[auth] refresh success user={}", user.getUsername());

            TokenResponse resp = new TokenResponse(
                    newAccess,
                    newRefresh,
                    jwtProperties.getAccessTtlSeconds(),
                    jwtProperties.getRefreshTtlSeconds(),
                    "Bearer",
                    user.getId(),
                    user.getUsername(),
                    roles
            );
            return ApiResponse.ok(resp);
        });
    }

    /**
     * 登出：Access Token + Refresh Token 同时入黑名单（TTL=各自剩余有效期）。
     */
    @PostMapping("/logout")
    public Mono<ApiResponse<Void>> logout(
            @RequestHeader(value = JwtConstants.AUTHORIZATION_HEADER, required = false) String authHeader,
            @RequestParam(value = "refreshToken", required = false) String refreshParam,
            @RequestBody(required = false) java.util.Map<String, String> body) {

        return Mono.fromRunnable(() -> {
            // Access Token 黑名单
            String accessToken = extractBearer(authHeader);
            if (accessToken != null) {
                blacklist.blacklistToken(accessToken, jwtService);
            }
            // Refresh Token 黑名单
            String refreshToken = extractRefreshToken(authHeader, refreshParam, body);
            if (refreshToken != null) {
                blacklist.blacklistToken(refreshToken, jwtService);
            }
            log.info("[auth] logout success");
        }).thenReturn(ApiResponse.ok());
    }

    /** 从 Authorization 头提取 Bearer Token。 */
    private String extractBearer(String authHeader) {
        if (authHeader == null || !authHeader.startsWith(JwtConstants.BEARER_PREFIX)) {
            return null;
        }
        return authHeader.substring(JwtConstants.BEARER_PREFIX.length()).trim();
    }

    /** 三种 Refresh Token 来源：body.refreshToken 参数 / query refreshToken / Bearer 头（兜底）。 */
    private String extractRefreshToken(String authHeader, String refreshParam,
                                       java.util.Map<String, String> body) {
        if (body != null && body.containsKey("refreshToken")) {
            return body.get("refreshToken");
        }
        if (refreshParam != null && !refreshParam.isBlank()) {
            return refreshParam;
        }
        return extractBearer(authHeader);
    }
}
