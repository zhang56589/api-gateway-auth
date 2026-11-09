package com.example.gateway.filter;

import com.example.gateway.auth.JwtConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 敏感 Header 过滤过滤器。
 *
 * <p>职责：在转发给下游之前，移除客户端伪造的内部头，然后重新注入**可信版本**
 * （从 AuthGlobalFilter 写入的 exchange.attributes 取值，而不是 trust 已经混在 header 里的值）。</p>
 *
 * <p>为什么这样做？Spring Cloud Gateway 的 mutate 链会让 AuthGlobalFilter 注入的可信头
 * 和客户端原始请求里伪造的同名头同时出现在 headers map 中。下游拿到的是两份值，
 * 存在被伪造值污染的风险。本过滤器：
 * <ol>
 *     <li>先移除所有敏感头（包括伪造的和可信的）</li>
 *     <li>再从 exchange.attributes 重新注入唯一可信值</li>
 * </ol></p>
 *
 * <p>order = -40（过滤器链最后，紧邻转发）</p>
 */
@Component
public class SensitiveHeaderFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(SensitiveHeaderFilter.class);

    private static final int ORDER = -40;

    /** 精确匹配要删除的头（大小写不敏感，HTTP 头规范）。 */
    private static final Set<String> EXACT_MATCH = new HashSet<>(Arrays.asList(
            JwtConstants.HEADER_USER_ID,
            JwtConstants.HEADER_USERNAME,
            JwtConstants.HEADER_ROLES,
            JwtConstants.HEADER_TOKEN_TYPE,
            JwtConstants.HEADER_TRACE_ID,
            "X-Forwarded-User"
    ));

    /** 前缀匹配要删除的头（所有 X-Internal-*）。 */
    private static final String INTERNAL_PREFIX = "X-Internal-";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest original = exchange.getRequest();
        ServerHttpRequest.Builder builder = original.mutate();

        // 0) 在移除之前，先把"可信头"的值存下来（从 JWT 解析结果 / attributes 取）
        String userId = exchange.getAttribute(AuthGlobalFilter.ATTR_USER_ID);
        String username = exchange.getAttribute(AuthGlobalFilter.ATTR_CLAIMS) != null
                ? ((io.jsonwebtoken.Claims) exchange.getAttribute(AuthGlobalFilter.ATTR_CLAIMS))
                        .get(JwtConstants.CLAIM_USERNAME, String.class)
                : null;
        Object rolesObj = exchange.getAttribute(AuthGlobalFilter.ATTR_CLAIMS) != null
                ? ((io.jsonwebtoken.Claims) exchange.getAttribute(AuthGlobalFilter.ATTR_CLAIMS))
                        .get(JwtConstants.CLAIM_ROLES, java.util.List.class)
                : null;
        String rolesStr = null;
        if (rolesObj instanceof java.util.List<?> list) {
            StringBuilder sb = new StringBuilder();
            for (Object item : list) {
                if (sb.length() > 0) sb.append(',');
                sb.append(item);
            }
            rolesStr = sb.toString();
        }
        String traceId = exchange.getAttribute(TraceIdFilter.ATTR_TRACE_ID);

        // 1) 先把所有敏感头从 headers map 中移除（无论来源）
        for (String header : original.getHeaders().keySet()) {
            boolean remove = false;
            for (String exact : EXACT_MATCH) {
                if (exact.equalsIgnoreCase(header)) {
                    remove = true;
                    break;
                }
            }
            if (!remove && header.regionMatches(true, 0, INTERNAL_PREFIX, 0, INTERNAL_PREFIX.length())) {
                remove = true;
            }
            if (remove) {
                builder.headers(h -> h.remove(header));
                log.debug("[sensitive] removed header={}", header);
            }
        }

        // 2) 重新注入可信头（只有在已认证时才注入）
        if (userId != null) {
            builder.header(JwtConstants.HEADER_USER_ID, userId);
            if (username != null) builder.header(JwtConstants.HEADER_USERNAME, username);
            if (rolesStr != null) builder.header(JwtConstants.HEADER_ROLES, rolesStr);
            log.debug("[sensitive] re-injected trusted headers userId={}", userId);
        }
        if (traceId != null) {
            builder.header(JwtConstants.HEADER_TRACE_ID, traceId);
        }

        ServerHttpRequest mutated = builder.build();
        ServerWebExchange mutatedExchange = exchange.mutate().request(mutated).build();

        return chain.filter(mutatedExchange);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
