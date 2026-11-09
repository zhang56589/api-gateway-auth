package com.example.gateway.filter;

import com.example.gateway.auth.JwtConstants;
import com.example.gateway.common.TraceIdHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * TraceId 过滤器 —— 整个过滤器链入口。
 *
 * <p>职责：
 * <ol>
 *     <li>从请求头 X-Trace-Id 取（客户端透传的），没有则生成 UUID</li>
 *     <li>写入 MDC + ThreadLocal（双写），供日志 pattern {@code %X{traceId}} 使用</li>
 *     <li>写入 exchange.attributes，供后续 filter 取值</li>
 *     <li>写回响应头 X-Trace-Id，下游服务可透传</li>
 *     <li>{@code finally} 中 clear MDC + ThreadLocal，**防止线程池复用导致脏数据**</li>
 * </ol></p>
 *
 * <p>order = -100（过滤器链最前置）</p>
 */
@Component
public class TraceIdFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(TraceIdFilter.class);

    private static final int ORDER = -100;

    /** exchange attribute 中存放 traceId 的 key */
    public static final String ATTR_TRACE_ID = "gatewayTraceId";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        // 1) 取客户端透传的 TraceId，没有则生成
        String incoming = exchange.getRequest().getHeaders().getFirst(JwtConstants.HEADER_TRACE_ID);
        String traceId = (incoming != null && !incoming.isBlank())
                ? incoming
                : TraceIdHolder.generate();

        // 2) MDC + ThreadLocal 双写
        TraceIdHolder.set(traceId);

        // 3) 写 exchange attribute（后续 filter 可取）
        exchange.getAttributes().put(ATTR_TRACE_ID, traceId);

        // 4) 写响应头
        exchange.getResponse().getHeaders().set(JwtConstants.HEADER_TRACE_ID, traceId);

        // 5) 写回下游请求（确保转发时 TraceId 透传）
        ServerHttpRequest mutated = exchange.getRequest().mutate()
                .header(JwtConstants.HEADER_TRACE_ID, traceId)
                .build();
        ServerWebExchange mutatedExchange = exchange.mutate().request(mutated).build();

        log.debug("[trace] traceId={} method={} path={}",
                traceId, exchange.getRequest().getMethod(), exchange.getRequest().getPath().value());

        return chain.filter(mutatedExchange)
                .doFinally(signalType -> {
                    // 6) finally 清理：防止 EventLoop 线程池复用导致 TraceId 串到下个请求
                    TraceIdHolder.remove();
                    MDC.remove(TraceIdHolder.KEY);
                });
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
