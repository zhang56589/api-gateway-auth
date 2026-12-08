package com.example.gateway;

import com.example.gateway.config.SignProperties;
import com.example.gateway.filter.AuthGlobalFilter;
import com.example.gateway.filter.SignVerifyFilter;
import com.example.gateway.sign.SignVerifier;
import com.example.gateway.sign.SignVerifier.SignVerifyException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Mono;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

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
    private SignProperties props;
    private StringRedisTemplate template;

    private static final String APP_SECRET = "test-app-secret-for-signing-do-not-use-in-production!!";

    @BeforeEach
    void setUp() {
        var host = redis.getHost();
        var mappedPort = redis.getMappedPort(REDIS_PORT);

        var connFactory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, mappedPort));
        template = new StringRedisTemplate(connFactory);

        props = new SignProperties();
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

    // ========== Filter 集成测试 ==========

    /** 构造一个带 claims + route metadata(sign-required=true) 的 exchange。 */
    private MockServerWebExchange buildExchange(String path, boolean signRequired,
                                                String timestamp, String nonce,
                                                String signature, String bodyHashHeader) {
        MockServerHttpRequest.BaseBuilder<?> reqBuilder = MockServerHttpRequest.get(path);
        if (timestamp != null)  reqBuilder.header("X-Timestamp", timestamp);
        if (nonce != null)      reqBuilder.header("X-Nonce", nonce);
        if (signature != null)  reqBuilder.header("X-Signature", signature);
        if (bodyHashHeader != null) reqBuilder.header(SignVerifyFilter.BODY_HASH_HEADER, bodyHashHeader);

        MockServerWebExchange exchange = MockServerWebExchange.from(reqBuilder.build());

        // 模拟 AuthGlobalFilter 已经塞好的 JWT claims（非 null 才会走签名校验分支）
        exchange.getAttributes().put(AuthGlobalFilter.ATTR_CLAIMS,
                Jwts.claims().subject("1").add("username", "alice").build());

        // 塞 Route metadata
        Route route = Route.async()
                .id("test-route")
                .uri("http://downstream")
                .predicate(ex -> true)
                .metadata(Map.of("sign-required", signRequired))
                .build();
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR, route);

        return exchange;
    }

    @Nested
    @DisplayName("SignVerifyFilter 集成")
    class FilterIntegration {

        private SignVerifyFilter filter;
        private AtomicBoolean chainCalled;
        private GatewayFilterChain chain;

        @BeforeEach
        void setUpFilter() {
            filter = new SignVerifyFilter(verifier, props, new ObjectMapper());
            chainCalled = new AtomicBoolean(false);
            chain = ex -> {
                chainCalled.set(true);
                return Mono.empty();
            };
        }

        @Test
        @DisplayName("sign-required=true + 合法签名 → chain 放行")
        void signRequired_validSignature_passes() {
            long ts = System.currentTimeMillis() / 1000;
            String nonce = "filter-ok-001";
            String bodyHash = verifier.sha256Hex("");
            String signature = buildSignature("GET", "/api/order", "", ts, nonce);

            MockServerWebExchange exchange = buildExchange("/api/order", true,
                    String.valueOf(ts), nonce, signature, bodyHash);

            filter.filter(exchange, chain).block();

            assertTrue(chainCalled.get(), "chain 应被调用，请求应放行");
            assertEquals(HttpStatus.OK, exchange.getResponse().getStatusCode());
        }

        @Test
        @DisplayName("sign-required=true + 缺 X-Timestamp → 401 阻断")
        void signRequired_missingHeader_blocked() {
            long ts = System.currentTimeMillis() / 1000;
            String nonce = "filter-missing-001";
            String signature = buildSignature("GET", "/api/order", "", ts, nonce);
            String bodyHash = verifier.sha256Hex("");

            // 不传 X-Timestamp
            MockServerWebExchange exchange = buildExchange("/api/order", true,
                    null, nonce, signature, bodyHash);

            filter.filter(exchange, chain).block();

            assertFalse(chainCalled.get(), "chain 不应被调用");
            assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        }

        @Test
        @DisplayName("sign-required=true + 过期 timestamp → 401 阻断")
        void signRequired_expiredTs_blocked() {
            long expiredTs = System.currentTimeMillis() / 1000 - 600; // 10 分钟前
            String nonce = "filter-expired-001";
            String signature = buildSignature("GET", "/api/order", "", expiredTs, nonce);
            String bodyHash = verifier.sha256Hex("");

            MockServerWebExchange exchange = buildExchange("/api/order", true,
                    String.valueOf(expiredTs), nonce, signature, bodyHash);

            filter.filter(exchange, chain).block();

            assertFalse(chainCalled.get(), "chain 不应被调用");
            assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        }

        @Test
        @DisplayName("sign-required=false → 不强制签名，直接放行")
        void notSignRequired_bypass() {
            // 啥头都不传
            MockServerWebExchange exchange = buildExchange("/api/admin", false,
                    null, null, null, null);

            filter.filter(exchange, chain).block();

            assertTrue(chainCalled.get(), "sign-required=false 应直接放行");
        }

        @Test
        @DisplayName("未认证（ATTR_CLAIMS 为 null）→ Filter 不介入，直接 chain")
        void noJwtClaims_bypass() {
            long ts = System.currentTimeMillis() / 1000;
            String nonce = "filter-noclaims";
            String signature = buildSignature("GET", "/api/order", "", ts, nonce);
            String bodyHash = verifier.sha256Hex("");

            MockServerWebExchange exchange = buildExchange("/api/order", true,
                    String.valueOf(ts), nonce, signature, bodyHash);
            // 清掉 ATTR_CLAIMS 模拟白名单路径
            exchange.getAttributes().remove(AuthGlobalFilter.ATTR_CLAIMS);

            filter.filter(exchange, chain).block();

            assertTrue(chainCalled.get(), "未认证的白名单路径应直接放行");
        }

        @Test
        @DisplayName("重放攻击（同一 nonce 两次）→ 第二次被 Filter 阻断")
        void signRequired_replay_blockedOnSecond() {
            long ts = System.currentTimeMillis() / 1000;
            String nonce = "filter-replay-001";
            String signature = buildSignature("GET", "/api/order", "", ts, nonce);
            String bodyHash = verifier.sha256Hex("");

            // 第一次
            MockServerWebExchange ex1 = buildExchange("/api/order", true,
                    String.valueOf(ts), nonce, signature, bodyHash);
            AtomicBoolean chain1 = new AtomicBoolean(false);
            filter.filter(ex1, ex -> { chain1.set(true); return Mono.empty(); }).block();
            assertTrue(chain1.get(), "第一次应放行");

            // 第二次（同样 nonce → 重放）
            MockServerWebExchange ex2 = buildExchange("/api/order", true,
                    String.valueOf(ts), nonce, signature, bodyHash);
            AtomicBoolean chain2 = new AtomicBoolean(false);
            filter.filter(ex2, ex -> { chain2.set(true); return Mono.empty(); }).block();

            assertFalse(chain2.get(), "第二次应被 nonce 防重放阻断");
            assertEquals(HttpStatus.UNAUTHORIZED, ex2.getResponse().getStatusCode());
        }
    }
}
