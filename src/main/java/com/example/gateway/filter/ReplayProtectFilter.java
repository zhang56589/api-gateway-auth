package com.example.gateway.filter;

import com.example.gateway.auth.TokenBlacklist;
import com.example.gateway.common.ApiResponse;
import com.example.gateway.common.TraceIdHolder;
import com.example.gateway.config.JwtProperties;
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
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Token 黑名单（防重放 / 强制失效）过滤器。
 *
 * <p>职责：校验上一环节 AuthGlobalFilter 已解析的 jti 是否已在 Redis 黑名单。</p>
 *
 * <p>设计逻辑：AuthGlobalFilter 已做白名单判断 + JWT 解析，所以这里**默认**进入的请求都已过白名单判断。
 * 若 exchange.attributes 中无 jti，说明是白名单跳过的请求，直接放行。</p>
 *
 * <p>order = -80（紧跟 Auth 之后）</p>
 */
@Component
public class ReplayProtectFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(ReplayProtectFilter.class);

    private static final int ORDER = -80;

    private final TokenBlacklist blacklist;
    private final JwtProperties jwtProperties;
    private final ObjectMapper objectMapper;

    public ReplayProtectFilter(TokenBlacklist blacklist,
                               JwtProperties jwtProperties,
                               ObjectMapper objectMapper) {
        this.blacklist = blacklist;
        this.jwtProperties = jwtProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        // 1) 取 AuthGlobalFilter 写入的 jti（白名单路径会没有）
        String jti = exchange.getAttribute(AuthGlobalFilter.ATTR_JTI);
        if (jti == null || jti.isBlank()) {
            // 白名单跳过的请求，直接放行
            return chain.filter(exchange);
        }

        // 2) 黑名单校验
        if (blacklist.isBlacklisted(jti)) {
            String traceId = TraceIdHolder.get();
            log.warn("[replay] token is blacklisted jti={}, traceId={}", jti, traceId);
            return writeUnauthorized(exchange, "Token has been revoked or logged out");
        }

        return chain.filter(exchange);
    }

    private Mono<Void> writeUnauthorized(ServerWebExchange exchange, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        ApiResponse<Void> body = ApiResponse.fail(ApiResponse.UNAUTHORIZED, message);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            bytes = ("{\"code\":401,\"message\":\"Token revoked\"}").getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
