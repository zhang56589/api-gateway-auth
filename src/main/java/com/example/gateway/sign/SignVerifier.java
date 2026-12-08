package com.example.gateway.sign;

import com.example.gateway.config.SignProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

/**
 * 请求签名校验器。
 *
 * <p>签名规范：
 * <pre>
 *   signStr = method + path + timestamp + nonce + bodyHash
 *   signature = Base64(HMAC-SHA256(appSecret, signStr))
 *   bodyHash  = SHA256(body) (body 为空时 bodyHash = SHA256(""))
 * </pre></p>
 *
 * <p>HTTP 头约定：{@code X-Timestamp}, {@code X-Nonce}, {@code X-Signature}.</p>
 */
@Component
public class SignVerifier {

    private static final Logger log = LoggerFactory.getLogger(SignVerifier.class);

    private static final String NONCE_KEY_PREFIX = "sign:nonce:";
    private static final String HMAC_ALGO = "HmacSHA256";
    private static final String SHA256_ALGO = "SHA-256";

    private final SignProperties props;
    private final StringRedisTemplate redis;

    public SignVerifier(SignProperties props, StringRedisTemplate redis) {
        this.props = props;
        this.redis = redis;
    }

    /**
     * 校验签名。失败抛 {@link SignVerifyException}，返回 true 表示成功。
     *
     * @param body 原始请求体（可为 null，内部会做 sha256Hex）
     */
    public boolean verify(String method, String path, String body,
                          String timestampHeader, String nonceHeader, String signatureHeader) {
        String bodyHash = sha256Hex(body == null ? "" : body);
        return verifyWithBodyHash(method, path, bodyHash, timestampHeader, nonceHeader, signatureHeader);
    }

    /**
     * 校验签名（调用方已提前算好 bodyHash 的场景，如网关 Filter 从 {@code X-Body-Hash} 头取）。
     *
     * <p>包含完整安全校验链：必填头 → 时间窗 → nonce 防重放 → HMAC-SHA256 恒定时间比对。</p>
     *
     * @param bodyHash 客户端提前算好的 SHA-256 hex 摘要（空 body 应为 SHA256("")）
     */
    public boolean verifyWithBodyHash(String method, String path, String bodyHash,
                                      String timestampHeader, String nonceHeader, String signatureHeader) {

        // 1) 必填项
        if (timestampHeader == null || nonceHeader == null || signatureHeader == null) {
            throw new SignVerifyException("Missing signature headers (X-Timestamp/X-Nonce/X-Signature)");
        }
        if (bodyHash == null) {
            throw new SignVerifyException("X-Body-Hash is null");
        }

        // 2) 时间窗校验（±window 秒）
        long timestamp;
        try {
            timestamp = Long.parseLong(timestampHeader);
        } catch (NumberFormatException e) {
            throw new SignVerifyException("X-Timestamp must be numeric");
        }
        long nowSec = System.currentTimeMillis() / 1000;
        long window = props.getTimestampWindow();
        if (Math.abs(nowSec - timestamp) > window) {
            log.warn("[sign] timestamp out of window ts={} now={} window={}", timestamp, nowSec, window);
            throw new SignVerifyException("Timestamp expired (window=" + window + "s)");
        }

        // 3) nonce 防重放：写 Redis SET NX + TTL
        String nonceKey = NONCE_KEY_PREFIX + nonceHeader;
        Boolean setOk = redis.opsForValue().setIfAbsent(nonceKey, "1", props.getNonceTtl(), java.util.concurrent.TimeUnit.SECONDS);
        if (!Boolean.TRUE.equals(setOk)) {
            log.warn("[sign] nonce replay detected nonce={}", nonceHeader);
            throw new SignVerifyException("Duplicate nonce (replay attack)");
        }

        // 4) 计算期望签名（bodyHash 直接复用调用方算好的）
        String signStr = nullToEmpty(method).toUpperCase() + nullToEmpty(path)
                + timestamp + nonceHeader + bodyHash;
        String expected = hmacSha256Base64(signStr, props.getAppSecret());

        // 5) 恒定时间比对（防时序攻击）
        if (!constantTimeEquals(expected, signatureHeader)) {
            log.warn("[sign] signature mismatch expected={} actual={}", expected, signatureHeader);
            throw new SignVerifyException("Signature verification failed");
        }

        return true;
    }

    /** HMAC-SHA256 + Base64 编码。 */
    public String hmacSha256Base64(String data, String secret) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGO);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGO));
            byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(raw);
        } catch (Exception ex) {
            throw new SignVerifyException("HMAC computation error", ex);
        }
    }

    /** SHA-256 hex 摘要（用于 bodyHash）。 */
    public String sha256Hex(String data) {
        try {
            MessageDigest md = MessageDigest.getInstance(SHA256_ALGO);
            byte[] raw = md.digest((data == null ? "" : data).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(raw.length * 2);
            for (byte b : raw) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception ex) {
            throw new SignVerifyException("SHA-256 error", ex);
        }
    }

    /** 恒定时间字符串比对（防时序攻击）。 */
    private boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        if (a.length() != b.length()) return false;
        int diff = 0;
        for (int i = 0; i < a.length(); i++) {
            diff |= a.charAt(i) ^ b.charAt(i);
        }
        return diff == 0;
    }

    private String nullToEmpty(String s) { return s == null ? "" : s; }

    public static class SignVerifyException extends RuntimeException {
        public SignVerifyException(String msg) { super(msg); }
        public SignVerifyException(String msg, Throwable cause) { super(msg, cause); }
    }
}
