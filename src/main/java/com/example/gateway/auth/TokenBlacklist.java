package com.example.gateway.auth;

import io.jsonwebtoken.Claims;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Token 黑名单。
 *
 * <p>核心特性：
 * <ul>
 *     <li>黑名单 key 格式：{@code jwt:bl:{jti}}</li>
 *     <li>TTL 动态计算：Token 剩余有效期（exp-now 秒），绝不能写死</li>
 *     <li>Redis 自动过期，无需定时清理任务</li>
 *     <li>登出 / 强制下线 / 管理员踢人 均调用 {@link #addToBlacklist(String, long)}</li>
 * </ul></p>
 */
@Component
public class TokenBlacklist {

    private static final Logger log = LoggerFactory.getLogger(TokenBlacklist.class);

    private static final String KEY_PREFIX = "jwt:bl:";

    private final StringRedisTemplate redis;

    public TokenBlacklist(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 将 jti 加入黑名单。
     *
     * @param jti  Token 唯一 ID
     * @param ttlSec 黑名单存活秒数（= Token 剩余有效期），≤0 时拒绝写入
     */
    public void addToBlacklist(String jti, long ttlSec) {
        if (jti == null || jti.isBlank()) {
            log.warn("[blacklist] skip add: jti is blank");
            return;
        }
        if (ttlSec <= 0) {
            log.debug("[blacklist] skip add for jti={}: ttl={} (already expired)", jti, ttlSec);
            return;
        }
        String key = KEY_PREFIX + jti;
        redis.opsForValue().set(key, "1", ttlSec, TimeUnit.SECONDS);
        log.info("[blacklist] added jti={}, ttl={}s", jti, ttlSec);
    }

    /** 用 JwtService 直接从 Token 计算 TTL 后入黑名单。 */
    public void blacklistToken(String token, JwtService jwtService) {
        try {
            Claims claims = jwtService.parseAllowExpired(token);
            String jti = claims.getId();
            long remaining = jwtService.remainingSeconds(claims);
            addToBlacklist(jti, remaining);
        } catch (Exception ex) {
            log.warn("[blacklist] failed to blacklist token: {}", ex.getMessage());
        }
    }

    /** 判断 jti 是否已在黑名单。 */
    public boolean isBlacklisted(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        return Boolean.TRUE.equals(redis.hasKey(KEY_PREFIX + jti));
    }
}
