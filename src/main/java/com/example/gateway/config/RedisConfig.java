package com.example.gateway.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/**
 * Redis 配置 + Lua 脚本注册。
 *
 * <p>在启动时：
 * <ol>
 *     <li>校验 {@link JwtProperties} 密钥长度 ≥ 32 字节</li>
 *     <li>加载 {@code resources/lua/rate_limit.lua} 并注册为 DefaultRedisScript Bean</li>
 * </ol>
 * Lua 脚本通过 Bean 形式注入，避免每限流一次就重新解析文本。</p>
 */
@Configuration
public class RedisConfig {

    private static final Logger log = LoggerFactory.getLogger(RedisConfig.class);

    /**
     * 令牌桶限流 Lua 脚本。
     *
     * <p>输入 KEYS: bucketKey（桶状态存储 key）
     * <p>输入 ARGV: capacity, refillRate, nowMillis
     * <p>返回：2 个值 { allowed(0/1), retryAfterSeconds }
     *
     * <p>实现细节：
     * <ul>
     *     <li>桶状态用 Hash 存储：tokens（当前 token 数）、lastRefill（上次补 token 的毫秒时间戳）</li>
     *     <li>首次访问时初始化桶：tokens=capacity, lastRefill=now</li>
     *     <li>每次请求按 (now - lastRefill) / 1000 * refillRate 补充 token，上限为 capacity</li>
     *     <li>消费 1 个 token；若不足则返回 0（被限流）和 retryAfter 秒数</li>
     *     <li>桶过期时间 = capacity / refillRate + 60 秒，防止僵尸 key 堆积</li>
     * </ul>
     */
    private static final String RATE_LIMIT_SCRIPT = loadScript("lua/rate_limit.lua");

    private final JwtProperties jwtProperties;

    public RedisConfig(JwtProperties jwtProperties) {
        this.jwtProperties = jwtProperties;
    }

    @PostConstruct
    public void init() {
        jwtProperties.validate();
        log.info("[gateway] JWT secret length={} bytes, accessTtl={}s, refreshTtl={}s",
                jwtProperties.getSecret().length(),
                jwtProperties.getAccessTtlSeconds(),
                jwtProperties.getRefreshTtlSeconds());
    }

    /** 令牌桶限流脚本。 */
    @Bean
    public DefaultRedisScript<java.util.List<Long>> rateLimitScript() {
        DefaultRedisScript<java.util.List<Long>> script = new DefaultRedisScript<>();
        script.setScriptText(RATE_LIMIT_SCRIPT);
        script.setResultType((Class<java.util.List<Long>>) (Class<?>) java.util.List.class);
        return script;
    }

    /**
     * 简易验证 Redis 连通性的 Bean（可按需使用）。
     */
    @Bean
    public RedisHealthProbe redisHealthProbe(StringRedisTemplate redis) {
        return () -> {
            try {
                redis.hasKey("__gateway_probe__");
                return true;
            } catch (Exception ex) {
                log.error("[gateway] Redis probe failed: {}", ex.getMessage());
                return false;
            }
        };
    }

    private static String loadScript(String path) {
        try (InputStream is = RedisConfig.class.getClassLoader().getResourceAsStream(path)) {
            if (is == null) {
                throw new IllegalStateException("Lua script not found on classpath: " + path);
            }
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load Lua script: " + path, e);
        }
    }

    /** 函数式接口，用于启动时探测 Redis。 */
    @FunctionalInterface
    public interface RedisHealthProbe {
        boolean probe();
    }
}
