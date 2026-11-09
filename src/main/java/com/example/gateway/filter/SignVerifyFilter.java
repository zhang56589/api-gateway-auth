package com.example.gateway.filter;

import com.example.gateway.common.ApiResponse;
import com.example.gateway.config.SignProperties;
import com.example.gateway.sign.SignVerifier;
import com.example.gateway.sign.SignVerifier.SignVerifyException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * HMAC-SHA256 请求签名校验过滤器。
 *
 * <p>职责：对路由 metadata 中 {@code sign-required=true} 的接口强制校验签名。</p>
 *
 * <p>签名规范：
 * <pre>
 *   signStr   = method + path + timestamp + nonce + bodyHash
 *   signature = Base64(HMAC-SHA256(appSecret, signStr))
 * </pre>
 *
 * <p>bodyHash 来源约定（避免 WebFlux body 一次性消费的复杂性）：
 * <ul>
 *     <li>优先从 HTTP 头 {@code X-Body-Hash} 读取（客户端提前算好）</li>
 *     <li>没传则视为空串（bodyHash = SHA256("")）</li>
 * </ul></p>
 *
 * <p>边界处理：白名单跳过、无 sign-required 默认不强制、空 body 用 SHA256("")。</p>
 *
 * <p>order = -50</p>
 */
@Component
public class SignVerifyFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(SignVerifyFilter.class);

    private static final int ORDER = -50;

    /** 客户端提前算好的 bodyHash 头（SHA-256 hex） */
    public static final String BODY_HASH_HEADER = "X-Body-Hash";

    private final SignVerifier verifier;
    private final SignProperties props;
    private final ObjectMapper objectMapper;

    public SignVerifyFilter(SignVerifier verifier,
                            SignProperties props,
                            ObjectMapper objectMapper) {
        this.verifier = verifier;
        this.props = props;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        // 1) 白名单跳过（AuthGlobalFilter 已做路径白名单 + JWT 解析）
        if (exchange.getAttribute(AuthGlobalFilter.ATTR_CLAIMS) == null) {
            return chain.filter(exchange);
        }

        // 2) 路由 metadata sign-required=true 才强制校验
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (!isSignRequired(route)) {
            return chain.filter(exchange);
        }

        ServerHttpRequest request = exchange.getRequest();

        // 3) 取签名相关头
        String timestampHeader = request.getHeaders().getFirst(props.header("timestamp"));
        String nonceHeader = request.getHeaders().getFirst(props.header("nonce"));
        String signatureHeader = request.getHeaders().getFirst(props.header("signature"));

        // 4) bodyHash（客户端提前算好放 X-Body-Hash；没传兜底 SHA256("")）
        String bodyHash = request.getHeaders().getFirst(BODY_HASH_HEADER);
        if (bodyHash == null || bodyHash.isBlank()) {
            bodyHash = verifier.sha256Hex("");
            log.debug("[sign] X-Body-Hash not provided, default to SHA256(empty)={}", bodyHash);
        }

        // 5) 校验
        try {
            String signStr = request.getMethod().name().toUpperCase()
                    + request.getURI().getPath()
                    + timestampHeader + nonceHeader + bodyHash;
            String expected = verifier.hmacSha256Base64(signStr, props.getAppSecret());

            if (!constantTimeEquals(expected, signatureHeader)) {
                log.warn("[sign] signature mismatch expected={} actual={}", expected, signatureHeader);
                return writeUnauthorized(exchange, "Signature verification failed");
            }
            log.debug("[sign] verify passed path={}", request.getURI().getPath());
        } catch (SignVerifyException ex) {
            log.warn("[sign] verify failed: {}", ex.getMessage());
            return writeUnauthorized(exchange, ex.getMessage());
        } catch (Exception ex) {
            log.error("[sign] unexpected error", ex);
            return writeUnauthorized(exchange, "Signature verification error");
        }

        return chain.filter(exchange);
    }

    private boolean isSignRequired(Route route) {
        if (route == null) return false;
        Map<String, Object> meta = route.getMetadata();
        Object v = meta.get("sign-required");
        if (v instanceof Boolean b) return b;
        if (v instanceof String s) return Boolean.parseBoolean(s);
        return false;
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

    private Mono<Void> writeUnauthorized(ServerWebExchange exchange, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        ApiResponse<Void> body = ApiResponse.fail(ApiResponse.UNAUTHORIZED, "SignVerify: " + message);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            bytes = ("{\"code\":401,\"message\":\"Signature invalid\"}").getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
