package com.example.gateway.common;

import org.slf4j.MDC;

import java.util.UUID;

/**
 * TraceId 上下文。
 *
 * <p>实现策略：MDC + ThreadLocal 双写，既支持日志 pattern 占位符，也支持响应头回写时取值。
 * 每个请求在 {@code TraceIdFilter}（order=-100）入口处初始化，请求结束时必须 remove，
 * 防止线程池复用导致 TraceId 串扰。</p>
 */
public final class TraceIdHolder {

    public static final String KEY = "traceId";

    private static final ThreadLocal<String> HOLDER = new ThreadLocal<>();

    private TraceIdHolder() {
    }

    public static String generate() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static void set(String traceId) {
        HOLDER.set(traceId);
        MDC.put(KEY, traceId);
    }

    public static String get() {
        String id = HOLDER.get();
        if (id == null) {
            id = MDC.get(KEY);
        }
        return id;
    }

    public static void remove() {
        HOLDER.remove();
        MDC.remove(KEY);
    }
}
