package com.example.gateway;

import com.example.gateway.config.SignProperties;
import com.example.gateway.sign.SignVerifier;
import com.example.gateway.sign.SignVerifier.SignVerifyException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.junit.jupiter.api.Assertions.*;

/**
 * SignVerifier 单元测试（Testcontainers Redis 用于 nonce 防重放校验）。
 */
@Testcontainers
@DisplayName("SignVerifier")
class SignVerifyTest {

    private static final int REDIS_PORT = 6379;

    @Container
    @SuppressWarnings("rawtypes")
    static GenericContainer redis = new GenericContainer("redis:7-alpine")
            .withExposedPorts(REDIS_PORT);

    private SignVerifier verifier;
    private StringRedisTemplate template;

    private static final String APP_SECRET = "test-app-secret-for-signing-do-not-use-in-production!!";

    @BeforeEach
    void setUp() {
        var host = redis.getHost();
        var mappedPort = redis.getMappedPort(REDIS_PORT);

        var connFactory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, mappedPort));
        template = new StringRedisTemplate(connFactory);

        SignProperties props = new SignProperties();
        props.setAppSecret(APP_SECRET);
        props.setTimestampWindow(300);   // ±5min
        props.setNonceTtl(300);          // 5min
        verifier = new SignVerifier(props, template);
    }

    /** 构造一个合法签名串。 */
    private String buildSignature(String method, String path, String body, long timestamp, String nonce) {
        String bodyHash = verifier.sha256Hex(body == null ? "" : body);
        String signStr = method.toUpperCase() + path + timestamp + nonce + bodyHash;
        return verifier.hmacSha256Base64(signStr, APP_SECRET);
    }

    // ========== 正常签名 ==========

    @Nested
    @DisplayName("正常签名")
    class HappyPath {

        @Test
        @DisplayName("合法签名通过")
        void ok() {
            long ts = System.currentTimeMillis() / 1000;
            String nonce = "nonce-ok-001";
            String signature = buildSignature("POST", "/api/order", "{\"a\":1}", ts, nonce);

            assertTrue(verifier.verify("POST", "/api/order", "{\"a\":1}",
                    String.valueOf(ts), nonce, signature));
        }

        @Test
        @DisplayName("空 body：bodyHash=SHA256(\"\") 仍可验签")
        void emptyBody() {
            long ts = System.currentTimeMillis() / 1000;
            String nonce = "nonce-empty-body";
            String signature = buildSignature("GET", "/api/ping", "", ts, nonce);
            assertTrue(verifier.verify("GET", "/api/ping", "",
                    String.valueOf(ts), nonce, signature));
        }
    }

    // ========== 时间窗 ==========

    @Nested
    @DisplayName("时间窗校验")
    class TimestampWindow {

        @Test
        @DisplayName("过期 10 分钟 → 失败")
        void expired() {
            long expiredTs = System.currentTimeMillis() / 1000 - 600;
            String nonce = "nonce-expired";
            String signature = buildSignature("GET", "/api/ping", "", expiredTs, nonce);
            assertThrows(SignVerifyException.class,
                    () -> verifier.verify("GET", "/api/ping", "",
                            String.valueOf(expiredTs), nonce, signature));
        }

        @Test
        @DisplayName("未来 10 分钟（时钟偏快） → 失败")
        void future() {
            long futureTs = System.currentTimeMillis() / 1000 + 600;
            String nonce = "nonce-future";
            String signature = buildSignature("GET", "/api/ping", "", futureTs, nonce);
            assertThrows(SignVerifyException.class,
                    () -> verifier.verify("GET", "/api/ping", "",
                            String.valueOf(futureTs), nonce, signature));
        }

        @Test
        @DisplayName("时间窗边界内（±4min） → 成功")
        void nearBoundary() {
            long nearTs = System.currentTimeMillis() / 1000 - 240;  // -4min, 在 ±5min 内
            String nonce = "nonce-near";
            String signature = buildSignature("GET", "/api/ping", "", nearTs, nonce);
            assertTrue(verifier.verify("GET", "/api/ping", "",
                    String.valueOf(nearTs), nonce, signature));
        }
    }

    // ========== nonce 重放（核心场景） ==========

    @Nested
    @DisplayName("nonce 防重放")
    class NonceReplay {

        @Test
        @DisplayName("同一 nonce 重复提交 → 第二次失败")
        void replay() {
            long ts = System.currentTimeMillis() / 1000;
            String nonce = "nonce-replay-001";
            String signature = buildSignature("GET", "/api/ping", "", ts, nonce);

            // 第一次：成功
            assertTrue(verifier.verify("GET", "/api/ping", "",
                    String.valueOf(ts), nonce, signature));

            // 第二次（同样 nonce）：重放，失败
            assertThrows(SignVerifyException.class,
                    () -> verifier.verify("GET", "/api/ping", "",
                            String.valueOf(ts), nonce, signature));
        }

        @Test
        @DisplayName("不同 nonce → 两次都成功")
        void differentNonce() {
            long ts = System.currentTimeMillis() / 1000;
            String sig1 = buildSignature("GET", "/api/ping", "", ts, "nonce-A");
            String sig2 = buildSignature("GET", "/api/ping", "", ts, "nonce-B");

            assertTrue(verifier.verify("GET", "/api/ping", "",
                    String.valueOf(ts), "nonce-A", sig1));
            assertTrue(verifier.verify("GET", "/api/ping", "",
                    String.valueOf(ts), "nonce-B", sig2));
        }
    }

    // ========== 签名篡改 ==========

    @Nested
    @DisplayName("签名篡改")
    class Tamper {

        @Test
        @DisplayName("path 篡改 → 签名不匹配")
        void pathTampered() {
            long ts = System.currentTimeMillis() / 1000;
            String nonce = "nonce-tamper-path";
            String signature = buildSignature("GET", "/api/order", "", ts, nonce);

            assertThrows(SignVerifyException.class,
                    () -> verifier.verify("GET", "/api/admin", "",
                            String.valueOf(ts), nonce, signature));
        }

        @Test
        @DisplayName("密钥不匹配 → 签名不匹配")
        void wrongSecret() {
            long ts = System.currentTimeMillis() / 1000;
            String nonce = "nonce-wrong-secret";
            // 用错误密钥算签名
            String signature = verifier.hmacSha256Base64(
                    "GET" + "/api/ping" + ts + nonce + verifier.sha256Hex(""),
                    "WRONG-SECRET!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!"
            );
            assertThrows(SignVerifyException.class,
                    () -> verifier.verify("GET", "/api/ping", "",
                            String.valueOf(ts), nonce, signature));
        }
    }

    // ========== 缺头 ==========

    @Nested
    @DisplayName("缺少签名头")
    class MissingHeader {

        @Test
        @DisplayName("三要素任一缺失 → 失败")
        void anyMissing() {
            long ts = System.currentTimeMillis() / 1000;
            String nonce = "nonce-missing";
            String signature = buildSignature("GET", "/api/ping", "", ts, nonce);

            assertThrows(SignVerifyException.class, () ->
                    verifier.verify("GET", "/api/ping", "", null, nonce, signature));
            assertThrows(SignVerifyException.class, () ->
                    verifier.verify("GET", "/api/ping", "", String.valueOf(ts), null, signature));
            assertThrows(SignVerifyException.class, () ->
                    verifier.verify("GET", "/api/ping", "", String.valueOf(ts), nonce, null));
        }
    }
}
