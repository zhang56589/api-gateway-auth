package com.example.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 限流配置属性（令牌桶）。
 */
@ConfigurationProperties(prefix = "ratelimit")
public class RateLimitProperties {

    /** 限流总开关 */
    private boolean enabled = true;

    /** 默认桶（兜底所有路由） */
    private Bucket defaultBucket = new Bucket(100, 10);

    /** 按用户限流 */
    private BucketConfig perUser = new BucketConfig(true, 50, 5);

    /** 按 IP 限流 */
    private BucketConfig perIp = new BucketConfig(true, 200, 20);

    /** 按路径限流 */
    private BucketConfig perPath = new BucketConfig(true, 1000, 100);

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public Bucket getDefaultBucket() {
        return defaultBucket;
    }

    public void setDefaultBucket(Bucket defaultBucket) {
        this.defaultBucket = defaultBucket;
    }

    public BucketConfig getPerUser() {
        return perUser;
    }

    public void setPerUser(BucketConfig perUser) {
        this.perUser = perUser;
    }

    public BucketConfig getPerIp() {
        return perIp;
    }

    public void setPerIp(BucketConfig perIp) {
        this.perIp = perIp;
    }

    public BucketConfig getPerPath() {
        return perPath;
    }

    public void setPerPath(BucketConfig perPath) {
        this.perPath = perPath;
    }

    /** 桶基础配置 */
    public static class Bucket {
        /** 桶容量（最大 token 数） */
        private long capacity;
        /** 每秒补充 token 数 */
        private long refillRate;

        public Bucket() {}

        public Bucket(long capacity, long refillRate) {
            this.capacity = capacity;
            this.refillRate = refillRate;
        }

        public long getCapacity() { return capacity; }
        public void setCapacity(long capacity) { this.capacity = capacity; }
        public long getRefillRate() { return refillRate; }
        public void setRefillRate(long refillRate) { this.refillRate = refillRate; }
    }

    /** 桶配置 + 是否启用 */
    public static class BucketConfig extends Bucket {
        private boolean enabled;

        public BucketConfig() {}

        public BucketConfig(boolean enabled, long capacity, long refillRate) {
            super(capacity, refillRate);
            this.enabled = enabled;
        }

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
    }
}
