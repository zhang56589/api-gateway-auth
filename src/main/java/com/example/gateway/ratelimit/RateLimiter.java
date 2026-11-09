package com.example.gateway.ratelimit;

import com.example.gateway.config.RateLimitProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * 令牌桶限流器。
 *
 * <p>核心实现：调用 {@link DefaultRedisScript}（第 2 批注册的 Lua 脚本），
 * 保证原子性 —— 从读桶 → 补 token → 消费 → 写回 一步完成。</p>
 */
@Component
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

    /** 限流 key 前缀 */
    public static final String KEY_PREFIX = "rl:";

    private final StringRedisTemplate redis;
    private final DefaultRedisScript<List<Long>> rateLimitScript;
    private final RateLimitProperties props;

    public RateLimiter(StringRedisTemplate redis,
                       DefaultRedisScript<List<Long>> rateLimitScript,
                       RateLimitProperties props) {
        this.redis = redis;
        this.rateLimitScript = rateLimitScript;
        this.props = props;
    }

    /**
     * 尝试消费一个 token。
     *
     * @param dimension 业务维度（user/ip/api）
     * @param value     维度值（userId / IP / path）
     * @param capacity  桶容量
     * @param refillRate 每秒补 token 数
     * @return 结果对象 {@link Result}
     */
    public Result tryAcquire(String dimension, String value, long capacity, long refillRate) {
        String bucketKey = KEY_PREFIX + dimension + ":" + sanitize(value);
        long nowMillis = System.currentTimeMillis();

        List<Long> result = redis.execute(
                rateLimitScript,
                Arrays.asList(bucketKey),
                String.valueOf(capacity),
                String.valueOf(refillRate),
                String.valueOf(nowMillis)
        );

        if (result == null || result.size() < 2) {
            // Redis 异常兜底：fail-open（不拦截，让请求过去，保证可用性）
            log.error("[ratelimit] Lua script returned null/invalid, fail-open key={}", bucketKey);
            return Result.pass(0);
        }
        long allowed = result.get(0);
        long retryAfter = result.get(1);
        if (allowed == 1) {
            return Result.pass(0);
        }
        log.debug("[ratelimit] throttled key={}, retryAfter={}s", bucketKey, retryAfter);
        return Result.throttled(retryAfter);
    }

    /**
     * 按配置多维度批量限流。任一维度触发就返回 throttled。
     */
    public MultiResult multiDimensionalCheck(String userId, String ip, String path) {
        long now = System.currentTimeMillis();

        // 用户维度
        if (props.getPerUser().isEnabled()) {
            Result r = tryAcquire("user", userId != null ? userId : "anon",
                    props.getPerUser().getCapacity(), props.getPerUser().getRefillRate());
            if (r.throttled()) return new MultiResult(r, "user");
        }
        // IP 维度
        if (props.getPerIp().isEnabled()) {
            Result r = tryAcquire("ip", ip != null ? ip : "unknown",
                    props.getPerIp().getCapacity(), props.getPerIp().getRefillRate());
            if (r.throttled()) return new MultiResult(r, "ip");
        }
        // 路径维度
        if (props.getPerPath().isEnabled()) {
            Result r = tryAcquire("api", path != null ? path : "/",
                    props.getPerPath().getCapacity(), props.getPerPath().getRefillRate());
            if (r.throttled()) return new MultiResult(r, "api");
        }
        return MultiResult.pass();
    }

    /** 对 key value 做安全转义（防止非法字符或太长）。 */
    private String sanitize(String raw) {
        if (raw == null) return "null";
        String sanitized = raw.replaceAll("[\\s\\\\/:*?\"<>|]", "_");
        return sanitized.length() > 128 ? sanitized.substring(0, 128) : sanitized;
    }

    /** 限流结果（单维度）。 */
    public record Result(boolean allowed, long retryAfterSeconds) {
        public static Result pass(long retryAfter) { return new Result(true, retryAfter); }
        public static Result throttled(long retryAfter) { return new Result(false, retryAfter); }
        public boolean throttled() { return !allowed; }
    }

    /** 多维度合并结果。 */
    public record MultiResult(Result result, String throttledDimension) {
        public static MultiResult pass() { return new MultiResult(Result.pass(0), null); }
        public boolean throttled() { return result != null && result.throttled(); }
        public long retryAfter() { return result != null ? result.retryAfterSeconds() : 0; }
    }
}
