package com.example.gateway.config;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Map;

/**
 * 请求签名校验配置。
 *
 * <p>签名算法：HMAC-SHA256(appSecret, method + path + timestamp + nonce + bodyHash)。</p>
 */
@ConfigurationProperties(prefix = "sign")
public class SignProperties {

    /** 签名密钥 */
    private String appSecret;

    /** 时间戳时间窗口（秒），±window 内有效 */
    private long timestampWindow = 300;

    /** nonce 防重放 TTL（秒） */
    private long nonceTtl = 300;

    /** 约定的 HTTP 头名 */
    private Map<String, String> header = Map.of(
            "timestamp", "X-Timestamp",
            "nonce", "X-Nonce",
            "signature", "X-Signature"
    );

    public String getAppSecret() {
        return appSecret;
    }

    public void setAppSecret(String appSecret) {
        this.appSecret = appSecret;
    }

    public long getTimestampWindow() {
        return timestampWindow;
    }

    public void setTimestampWindow(long timestampWindow) {
        this.timestampWindow = timestampWindow;
    }

    public long getNonceTtl() {
        return nonceTtl;
    }

    public void setNonceTtl(long nonceTtl) {
        this.nonceTtl = nonceTtl;
    }

    public Map<String, String> getHeader() {
        return header;
    }

    public void setHeader(Map<String, String> header) {
        this.header = header;
    }

    public String header(String key) {
        return header.getOrDefault(key, key);
    }

    /** 启动时校验密钥：非空 + 长度 ≥ 16 字节（HMAC-SHA256 最低合理长度）。 */
    @PostConstruct
    public void validate() {
        if (appSecret == null || appSecret.isBlank()) {
            throw new IllegalStateException(
                    "sign.app-secret (env SIGN_APP_SECRET) must be configured, empty fallback is not allowed");
        }
        if (appSecret.length() < 16) {
            throw new IllegalStateException(
                    "sign.app-secret is too short, must be at least 16 bytes, current length=" + appSecret.length());
        }
    }
}
