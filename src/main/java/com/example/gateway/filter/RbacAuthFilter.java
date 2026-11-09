package com.example.gateway.filter;

import com.example.gateway.common.ApiResponse;
import com.example.gateway.rbac.RbacChecker;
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
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * RBAC 接口级授权过滤器。
 *
 * <p>职责：读取当前请求命中的 Route.metadata.required-roles，
 * 与 AuthGlobalFilter 已写入请求头的 X-Roles 做比对。</p>
 *
 * <p>前置依赖：AuthGlobalFilter（已解析 JWT 并写入 X-Roles 头）。</p>
 *
 * <p>order = -70</p>
 */
@Component
public class RbacAuthFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(RbacAuthFilter.class);

    private static final int ORDER = -70;

    /** metadata key */
    public static final String META_REQUIRED_ROLES = "required-roles";

    /** 当 required-roles 值是 List 时使用；字符串时用逗号分隔 */
    private final RbacChecker rbacChecker;
    private final ObjectMapper objectMapper;

    public RbacAuthFilter(RbacChecker rbacChecker, ObjectMapper objectMapper) {
        this.rbacChecker = rbacChecker;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        // 1) 白名单跳过（AuthGlobalFilter 已写入 attributes）
        if (exchange.getAttribute(AuthGlobalFilter.ATTR_CLAIMS) == null) {
            return chain.filter(exchange);
        }

        // 2) 获取命中的 Route（ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR）
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        if (route == null) {
            // 无 Route（fallback 情况），放行交给下游处理
            return chain.filter(exchange);
        }
        Map<String, Object> metadata = route.getMetadata();
        if (metadata == null || !metadata.containsKey(META_REQUIRED_ROLES)) {
            // 路由未配置 required-roles，放行
            return chain.filter(exchange);
        }

        // 3) 解析 required-roles（可能是 List 或 String）
        List<String> requiredRoles = parseRequiredRoles(metadata.get(META_REQUIRED_ROLES));
        if (requiredRoles.isEmpty()) {
            return chain.filter(exchange);
        }

        // 4) 取用户角色（AuthGlobalFilter 已写入 X-Roles 头）
        String rolesHeader = exchange.getRequest().getHeaders().getFirst("X-Roles");
        List<String> userRoles = rbacChecker.parseRoles(rolesHeader);

        // 5) OR 语义校验
        if (!rbacChecker.hasAnyRole(userRoles, requiredRoles)) {
            log.warn("[rbac] forbidden path={}, required={}, user={}",
                    exchange.getRequest().getPath().value(), requiredRoles, userRoles);
            return writeForbidden(exchange, "Insufficient roles. Required: " + requiredRoles);
        }

        return chain.filter(exchange);
    }

    @SuppressWarnings("unchecked")
    private List<String> parseRequiredRoles(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object o : list) {
                result.add(String.valueOf(o));
            }
        } else if (value instanceof String s) {
            for (String item : s.split(",")) {
                String t = item.trim();
                if (!t.isEmpty()) result.add(t);
            }
        } else if (value instanceof String[] arr) {
            result.addAll(java.util.Arrays.asList(arr));
        }
        return result;
    }

    private Mono<Void> writeForbidden(ServerWebExchange exchange, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.FORBIDDEN);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        ApiResponse<Void> body = ApiResponse.fail(ApiResponse.FORBIDDEN, message);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException e) {
            bytes = ("{\"code\":403,\"message\":\"Forbidden\"}").getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
