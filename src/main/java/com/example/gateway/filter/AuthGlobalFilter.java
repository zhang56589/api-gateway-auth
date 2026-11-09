package com.example.gateway.filter;

import com.example.gateway.auth.JwtConstants;
import com.example.gateway.auth.JwtService;
import com.example.gateway.auth.JwtService.JwtValidationException;
import com.example.gateway.common.ApiResponse;
import com.example.gateway.config.JwtProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * JWT 认证过滤器。
 *
 * <p>职责：
 * <ol>
 *     <li>白名单路径直接跳过（交给下一个 filter）</li>
 *     <li>提取 Authorization: Bearer xxx，解析 JWT（签名/过期校验）</li>
 *     <li>**强制** Access Token 类型校验（防止 Refresh Token 混进来）</li>
 *     <li>将 userId / username / roles 写入请求头，供下游服务信任</li>
 * </ol></p>
 *
 * <p>order = -90（紧跟 TraceId 之后）</p>
 */
@Component
public class AuthGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(AuthGlobalFilter.class);

    private static final int ORDER = -90;

    private final JwtService jwtService;
    private final JwtProperties jwtProperties;
    private final ObjectMapper objectMapper;

    public AuthGlobalFilter(JwtService jwtService,
                            JwtProperties jwtProperties,
                            ObjectMapper objectMapper) {
        this.jwtService = jwtService;
        this.jwtProperties = jwtProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        // 1) 白名单路径直接跳过
        String path = exchange.getRequest().getPath().value();
        if (isWhitelisted(path)) {
            log.debug("[auth] skip whitelisted path={}", path);
            return chain.filter(exchange);
        }

        // 2) 提取 Bearer Token
        String authHeader = exchange.getRequest().getHeaders().getFirst(JwtConstants.AUTHORIZATION_HEADER);
        if (authHeader == null || !authHeader.startsWith(JwtConstants.BEARER_PREFIX)) {
            log.warn("[auth] missing Authorization header, path={}", path);
            return writeUnauthorized(exchange, "Missing or malformed Authorization header");
        }
        String token = authHeader.substring(JwtConstants.BEARER_PREFIX.length()).trim();
        if (token.isBlank()) {
            return writeUnauthorized(exchange, "Token is empty");
        }

        // 3) 解析 + 校验（签名 + 过期 + issuer）
        Claims claims;
        try {
            claims = jwtService.parse(token);
        } catch (JwtValidationException ex) {
            log.warn("[auth] token invalid: {}", ex.getMessage());
            return writeUnauthorized(exchange, ex.getMessage());
        }

        // 4) 强制 Access Token 类型（防止 Refresh Token 当 Access 用）
        if (!jwtService.isAccessToken(claims)) {
            log.warn("[auth] token is not Access type, path={}", path);
            return writeUnauthorized(exchange, "Not an access token");
        }

        // 5) 解析并注入请求头（下游信任）
        String userId = claims.getSubject();
        String username = claims.get(JwtConstants.CLAIM_USERNAME, String.class);
        List<String> roles = claims.get(JwtConstants.CLAIM_ROLES, List.class);

        ServerHttpRequest mutated = exchange.getRequest().mutate()
                .header(JwtConstants.HEADER_USER_ID, userId)
                .header(JwtConstants.HEADER_USERNAME, username != null ? username : "")
                .header(JwtConstants.HEADER_ROLES, roles != null ? String.join(",", roles) : "")
                .header(JwtConstants.HEADER_TOKEN_TYPE, JwtConstants.TYPE_ACCESS)
                .build();

        ServerWebExchange mutatedExchange = exchange.mutate().request(mutated).build();

        // 6) 同时把 claims 存进 exchange attributes，供 ReplayProtect / Rbac 后续 filter 直接用
        mutatedExchange.getAttributes().put(AuthGlobalFilter.ATTR_CLAIMS, claims);
        mutatedExchange.getAttributes().put(AuthGlobalFilter.ATTR_JTI, claims.getId());
        mutatedExchange.getAttributes().put(AuthGlobalFilter.ATTR_USER_ID, userId);

        log.debug("[auth] authenticated userId={}, username={}, roles={}", userId, username, roles);

        return chain.filter(mutatedExchange);
    }

    /** exchange attributes 中 claims / jti / userId 的 key（给下游 filter 复用）。 */
    public static final String ATTR_CLAIMS = "gatewayJwtClaims";
    public static final String ATTR_JTI = "gatewayJti";
    public static final String ATTR_USER_ID = "gatewayUserId";

    /** 白名单判断：支持 exact match 与前缀 match（如 /auth/** 白名单覆盖 /auth/login、/auth/refresh 等）。 */
    private boolean isWhitelisted(String path) {
        List<String> list = jwtProperties.getWhitelist();
        if (list == null || list.isEmpty()) {
            return false;
        }
        for (String p : list) {
            if (p.equals(path)) {
                return true;
            }
            if (p.endsWith("/**") && path.startsWith(p.substring(0, p.length() - 3))) {
                return true;
            }
        }
        return false;
    }

    /** 统一返回 401 JSON 响应。 */
    private Mono<Void> writeUnauthorized(ServerWebExchange exchange, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        ApiResponse<Void> body = ApiResponse.fail(ApiResponse.UNAUTHORIZED, message);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            bytes = ("{\"code\":401,\"message\":\"Unauthorized\"}").getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
