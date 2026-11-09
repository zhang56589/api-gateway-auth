package com.example.gateway;

import com.example.gateway.config.RateLimitProperties;
import com.example.gateway.ratelimit.RateLimiter;
import com.example.gateway.ratelimit.RateLimiter.Result;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * RateLimiter 单元测试（Testcontainers 真实 Redis + **真 Lua 脚本执行**，绝对不 Mock）。
 */
@Testcontainers
@DisplayName("RateLimiter (真实 Redis + Lua)")
class RateLimiterTest {

    private static final int REDIS_PORT = 6379;

    @Container
    @SuppressWarnings("rawtypes")
    static GenericContainer redis = new GenericContainer("redis:7-alpine")
            .withExposedPorts(REDIS_PORT);

    private RateLimiter rateLimiter;

    @BeforeEach
    void setUp() {
        var host = redis.getHost();
        var mappedPort = redis.getMappedPort(REDIS_PORT);

        var connFactory = new org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory(
                new org.springframework.data.redis.connection.RedisStandaloneConfiguration(host, mappedPort)
        );
        StringRedisTemplate template = new StringRedisTemplate(connFactory);

        // 真正加载 Lua 脚本（和 RedisConfig 生产代码完全一致）
        String luaText;
        try (InputStream is = RateLimiterTest.class.getClassLoader()
                .getResourceAsStream("lua/rate_limit.lua")) {
            luaText = new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        DefaultRedisScript<List<Long>> script = new DefaultRedisScript<>();
        script.setScriptText(luaText);
        script.setResultType((Class<List<Long>>) (Class<?>) List.class);

        RateLimitProperties props = new RateLimitProperties();
        rateLimiter = new RateLimiter(template, script, props);
    }

    // ========== 基础放行 ==========

    @Nested
    @DisplayName("基础放行")
    class Basic {

        @Test
        @DisplayName("首次请求 → 放行")
        void firstPass() {
            Result r = rateLimiter.tryAcquire("user", "u1", 5, 1);
            assertTrue(r.allowed());
            assertEquals(0, r.retryAfterSeconds());
        }
    }

    // ========== 容量边界 ==========

    @Nested
    @DisplayName("容量边界（核心场景）")
    class CapacityBoundary {

        @Test
        @DisplayName("容量=1: 第 1 次放行, 第 2 次立即拦截")
        void capacityOne() {
            Result first = rateLimiter.tryAcquire("ip", "1.2.3.4", 1, 100);
            assertTrue(first.allowed(), "第1次应放行");

            Result second = rateLimiter.tryAcquire("ip", "1.2.3.4", 1, 100);
            assertFalse(second.allowed(), "第2次应被拦截（桶容量=1）");
            assertTrue(second.retryAfterSeconds() >= 0);
        }

        @Test
        @DisplayName("容量=3: 前 3 次放行, 第 4 次拦截")
        void capacityThree() {
            for (int i = 0; i < 3; i++) {
                Result r = rateLimiter.tryAcquire("api", "/test", 3, 1000);
                assertTrue(r.allowed(), "第" + (i + 1) + "次应放行");
            }
            Result r4 = rateLimiter.tryAcquire("api", "/test", 3, 1000);
            assertFalse(r4.allowed(), "第4次应被拦截");
        }
    }

    // ========== 令牌补充 ==========

    @Nested
    @DisplayName("令牌补充（核心场景）")
    class Refill {

        @Test
        @DisplayName("容量=1 速率=1/s: 拦截后等 1s 恢复放行")
        void refillOneSec() throws InterruptedException {
            // 打满桶
            rateLimiter.tryAcquire("ip", "refill-test", 1, 1);
            Result blocked = rateLimiter.tryAcquire("ip", "refill-test", 1, 1);
            assertFalse(blocked.allowed());

            // 等 1.1s，令牌补充 1 个
            Thread.sleep(1100);
            Result recover = rateLimiter.tryAcquire("ip", "refill-test", 1, 1);
            assertTrue(recover.allowed(), "令牌补充后应恢复放行");
        }
    }

    // ========== retryAfter 计算 ==========

    @Nested
    @DisplayName("Retry-After 计算")
    class RetryAfter {

        @Test
        @DisplayName("限流时 retryAfter >= 1")
        void positiveRetryAfter() {
            // 打满
            rateLimiter.tryAcquire("ip", "ra-test", 1, 1);
            Result blocked = rateLimiter.tryAcquire("ip", "ra-test", 1, 1);
            assertFalse(blocked.allowed());
            assertTrue(blocked.retryAfterSeconds() >= 1);
        }
    }

    // ========== key 隔离 ==========

    @Nested
    @DisplayName("不同 key 隔离")
    class KeyIsolation {

        @Test
        @DisplayName("不同 ip 各自独立限流桶")
        void differentKeysIsolated() {
            rateLimiter.tryAcquire("ip", "1.1.1.1", 1, 1000);
            Result blockA = rateLimiter.tryAcquire("ip", "1.1.1.1", 1, 1000);
            assertFalse(blockA.allowed(), "ip1 已限流");

            Result passB = rateLimiter.tryAcquire("ip", "2.2.2.2", 1, 1000);
            assertTrue(passB.allowed(), "ip2 应放行（独立桶）");
        }
    }
}
