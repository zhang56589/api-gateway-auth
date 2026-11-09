package com.example.gateway.filter;

import com.example.gateway.auth.JwtConstants;
import com.example.gateway.common.ApiResponse;
import com.example.gateway.config.RateLimitProperties;
import com.example.gateway.ratelimit.RateLimiter;
import com.example.gateway.ratelimit.RateLimiter.MultiResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * 多维度令牌桶限流过滤器。
 *
 * <p>职责：对 userId / IP / path 三维度同时执行限流检查，任一触发则返回 429。</p>
 *
 * <p>order = -60</p>
 */
@Component
public class RateLimitFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    private static final int ORDER = -60;

    private final RateLimiter rateLimiter;
    private final RateLimitProperties props;
    private final ObjectMapper objectMapper;

    public RateLimitFilter(RateLimiter rateLimiter,
                           RateLimitProperties props,
                           ObjectMapper objectMapper) {
        this.rateLimiter = rateLimiter;
        this.props = props;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!props.isEnabled()) {
            return chain.filter(exchange);
        }

        ServerHttpRequest request = exchange.getRequest();

        // 1) userId（AuthGlobalFilter 已写入 X-User-Id）
        String userId = request.getHeaders().getFirst(JwtConstants.HEADER_USER_ID);
        if (userId == null) {
            // 白名单路径跳过 JWT，但限流仍然生效（用 IP/path 维度）
            userId = "anon";
        }

        // 2) 客户端 IP（处理 X-Forwarded-For）
        String ip = extractClientIp(request);

        // 3) 请求路径
        String path = request.getURI().getPath();

        // 4) 多维度检查
        MultiResult check = rateLimiter.multiDimensionalCheck(userId, ip, path);
        if (check.throttled()) {
            log.warn("[ratelimit] throttled user={}, ip={}, path={}, dim={}, retryAfter={}s",
                    userId, ip, path, check.throttledDimension(), check.retryAfter());
            return writeThrottled(exchange, check.retryAfter());
        }

        return chain.filter(exchange);
    }

    /** 提取客户端真实 IP，支持 X-Forwarded-For / X-Real-IP 头。 */
    private String extractClientIp(ServerHttpRequest request) {
        String xff = request.getHeaders().getFirst("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            // 取第一个 IP（最靠近客户端）
            return xff.split(",")[0].trim();
        }
        String realIp = request.getHeaders().getFirst("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote != null && remote.getAddress() != null) {
            return remote.getAddress().getHostAddress();
        }
        return "unknown";
    }

    /** 返回 429 + Retry-After 响应头 + 统一 JSON 体。 */
    private Mono<Void> writeThrottled(ServerWebExchange exchange, long retryAfter) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().set("Retry-After", String.valueOf(Math.max(retryAfter, 1)));

        ApiResponse<Void> body = ApiResponse.fail(ApiResponse.TOO_MANY_REQUESTS,
                "Rate limit exceeded. Retry after " + Math.max(retryAfter, 1) + " seconds");
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            bytes = ("{\"code\":429,\"message\":\"Rate limit exceeded\"}").getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
