package com.example.gateway.config;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * JWT 配置属性。
 */
@ConfigurationProperties(prefix = "jwt")
public class JwtProperties {

    /** 签名密钥，长度必须 ≥ 32 字节 */
    private String secret;

    /** Access Token 有效期（秒） */
    private long accessTtlSeconds = 1800;

    /** Refresh Token 有效期（秒） */
    private long refreshTtlSeconds = 604800;

    /** JWT 签发者 */
    private String issuer = "api-gateway-auth";

    /** 白名单路径（完全跳过过滤器链） */
    private List<String> whitelist = new ArrayList<>();

    public String getSecret() {
        return secret;
    }

    public void setSecret(String secret) {
        this.secret = secret;
    }

    public long getAccessTtlSeconds() {
        return accessTtlSeconds;
    }

    public void setAccessTtlSeconds(long accessTtlSeconds) {
        this.accessTtlSeconds = accessTtlSeconds;
    }

    public long getRefreshTtlSeconds() {
        return refreshTtlSeconds;
    }

    public void setRefreshTtlSeconds(long refreshTtlSeconds) {
        this.refreshTtlSeconds = refreshTtlSeconds;
    }

    public String getIssuer() {
        return issuer;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }

    public List<String> getWhitelist() {
        return whitelist;
    }

    public void setWhitelist(List<String> whitelist) {
        this.whitelist = whitelist;
    }

    /** 启动时校验密钥：非空 + 长度 ≥ 32 字节（256 bit）。 */
    @PostConstruct
    public void validate() {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException(
                    "jwt.secret (env JWT_SECRET) must be configured, empty fallback is not allowed");
        }
        if (secret.length() < 32) {
            throw new IllegalStateException(
                    "jwt.secret must be at least 32 bytes (256 bits), current length=" + secret.length());
        }
    }
}
