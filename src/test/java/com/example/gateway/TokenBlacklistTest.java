package com.example.gateway;

import com.example.gateway.auth.JwtService;
import com.example.gateway.auth.TokenBlacklist;
import com.example.gateway.config.JwtProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TokenBlacklist 单元测试（Testcontainers 真实 Redis）。
 */
@Testcontainers
@DisplayName("TokenBlacklist")
class TokenBlacklistTest {

    private static final int REDIS_PORT = 6379;

    @Container
    @SuppressWarnings("rawtypes")
    static GenericContainer redis = new GenericContainer("redis:7-alpine")
            .withExposedPorts(REDIS_PORT);

    private TokenBlacklist blacklist;
    private JwtService jwtService;

    @BeforeEach
    void setUp() {
        var host = redis.getHost();
        var mappedPort = redis.getMappedPort(REDIS_PORT);

        var connFactory = new org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory(
                new org.springframework.data.redis.connection.RedisStandaloneConfiguration(host, mappedPort)
        );
        StringRedisTemplate template = new StringRedisTemplate(connFactory);

        blacklist = new TokenBlacklist(template);

        JwtProperties props = new JwtProperties();
        props.setSecret("test-secret-key-with-32-bytes-minimum-for-hs256-signing!");
        props.setAccessTtlSeconds(10);
        props.setRefreshTtlSeconds(20);
        props.setIssuer("test-issuer");
        jwtService = new JwtService(props);
    }

    @Nested
    @DisplayName("黑名单操作")
    class Operations {

        @Test
        @DisplayName("加黑名单 + 立即判断 → 被拦截")
        void addAndCheck() {
            blacklist.addToBlacklist("jti-001", 60);
            assertTrue(blacklist.isBlacklisted("jti-001"));
        }

        @Test
        @DisplayName("不存在 jti → 不被拦截")
        void notExist() {
            assertFalse(blacklist.isBlacklisted("never-seen"));
        }

        @Test
        @DisplayName("空白 jti / ttl<=0 → 拒绝写入")
        void blankJtiOrZeroTtl() {
            blacklist.addToBlacklist(null, 60);
            blacklist.addToBlacklist("", 60);
            blacklist.addToBlacklist("jti-002", 0);
            blacklist.addToBlacklist("jti-003", -1);
            assertFalse(blacklist.isBlacklisted("jti-002"));
            assertFalse(blacklist.isBlacklisted("jti-003"));
        }
    }

    @Nested
    @DisplayName("动态 TTL（核心场景）")
    class DynamicTtl {

        @Test
        @DisplayName("blacklistToken: 用 JwtService 动态计算 TTL")
        void viaJwtService() {
            String token = jwtService.issueAccessToken("1", "a", java.util.List.of("ROLE_USER"));
            blacklist.blacklistToken(token, jwtService);
            // jti 应该在黑名单
            String jti = jwtService.parse(token).getId();
            assertTrue(blacklist.isBlacklisted(jti));
        }

        @Test
        @DisplayName("加黑名单 TTL=2s → 3s 后自动失效（Redis 自动清理）")
        void autoExpire() throws InterruptedException {
            blacklist.addToBlacklist("jti-expire-001", 2);
            assertTrue(blacklist.isBlacklisted("jti-expire-001"));
            Thread.sleep(3000);
            assertFalse(blacklist.isBlacklisted("jti-expire-001"));
        }
    }
}
