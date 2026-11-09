package com.example.gateway.auth;

import com.example.gateway.config.JwtProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.UnsupportedJwtException;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.SignatureException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * JWT 服务：签发 + 校验 + 解析。
 *
 * <p>设计要点：
 * <ul>
 *     <li>签发 Access / Refresh 双 Token，用 {@code type} claim 做硬区分，防混用</li>
 *     <li>每个 Token 带 {@code jti}（唯一 ID），供黑名单锚点</li>
 *     <li>Access Token 携带 userId / username / roles 供下游透传</li>
 *     <li>Refresh Token 仅用于换发，不承载权限信息，降低泄露风险</li>
 * </ul></p>
 */
@Component
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);

    private final JwtProperties props;
    private final SecretKey signingKey;

    public JwtService(JwtProperties props) {
        this.props = props;
        this.signingKey = Keys.hmacShaKeyFor(props.getSecret().getBytes(StandardCharsets.UTF_8));
    }

    /** 签发 Access Token。 */
    public String issueAccessToken(String userId, String username, List<String> roles) {
        long now = System.currentTimeMillis();
        Date issuedAt = new Date(now);
        Date expires = new Date(now + props.getAccessTtlSeconds() * 1000L);

        return Jwts.builder()
                .subject(userId)
                .id(UUID.randomUUID().toString())
                .claim(JwtConstants.CLAIM_TYPE, JwtConstants.TYPE_ACCESS)
                .claim(JwtConstants.CLAIM_USERNAME, username)
                .claim(JwtConstants.CLAIM_ROLES, roles == null ? Collections.emptyList() : roles)
                .issuedAt(issuedAt)
                .expiration(expires)
                .issuer(props.getIssuer())
                .signWith(signingKey)
                .compact();
    }

    /** 签发 Refresh Token（不含权限，仅 userId + jti + type）。 */
    public String issueRefreshToken(String userId) {
        long now = System.currentTimeMillis();
        Date issuedAt = new Date(now);
        Date expires = new Date(now + props.getRefreshTtlSeconds() * 1000L);

        return Jwts.builder()
                .subject(userId)
                .id(UUID.randomUUID().toString())
                .claim(JwtConstants.CLAIM_TYPE, JwtConstants.TYPE_REFRESH)
                .issuedAt(issuedAt)
                .expiration(expires)
                .issuer(props.getIssuer())
                .signWith(signingKey)
                .compact();
    }

    /** 校验并解析 Token。成功返回 Claims，失败抛 {@link JwtValidationException}。 */
    public Claims parse(String token) {
        if (token == null || token.isBlank()) {
            throw new JwtValidationException("Token is empty");
        }
        try {
            return Jwts.parser()
                    .verifyWith(signingKey)
                    .requireIssuer(props.getIssuer())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
        } catch (ExpiredJwtException ex) {
            throw new JwtValidationException("Token expired", ex);
        } catch (MalformedJwtException | UnsupportedJwtException | SignatureException ex) {
            throw new JwtValidationException("Token invalid: " + ex.getMessage(), ex);
        } catch (IllegalArgumentException ex) {
            throw new JwtValidationException("Token format error", ex);
        }
    }

    /** 判断 Token 类型是否为 Access。 */
    public boolean isAccessToken(Claims claims) {
        return JwtConstants.TYPE_ACCESS.equals(claims.get(JwtConstants.CLAIM_TYPE, String.class));
    }

    /** 判断 Token 类型是否为 Refresh。 */
    public boolean isRefreshToken(Claims claims) {
        return JwtConstants.TYPE_REFRESH.equals(claims.get(JwtConstants.CLAIM_TYPE, String.class));
    }

    /**
     * 计算 Token 剩余有效秒数（用于黑名单 TTL）。
     * 返回 -1 表示已过期（不应该入黑名单）。
     */
    public long remainingSeconds(Claims claims) {
        Date exp = claims.getExpiration();
        if (exp == null) {
            return props.getAccessTtlSeconds(); // 兜底：无 exp claim 时用 access ttl
        }
        long remaining = (exp.getTime() - System.currentTimeMillis()) / 1000;
        return Math.max(0, remaining);
    }

    /** 从 Token 字符串提取所有 claims（包括过期 Token，用于黑名单 TTL 计算）。 */
    public Claims parseAllowExpired(String token) {
        if (token == null || token.isBlank()) {
            throw new JwtValidationException("Token is empty");
        }
        try {
            return Jwts.parser()
                    .verifyWith(signingKey)
                    .requireIssuer(props.getIssuer())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
        } catch (ExpiredJwtException ex) {
            // 关键：过期 Token 也要能取到 claims，才能算剩余时间写黑名单 TTL=0~60s
            return ex.getClaims();
        }
    }

    /** 简易异常包装。 */
    public static class JwtValidationException extends RuntimeException {
        public JwtValidationException(String msg) { super(msg); }
        public JwtValidationException(String msg, Throwable cause) { super(msg, cause); }
    }
}
