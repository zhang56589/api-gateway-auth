package com.example.gateway.common;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 网关统一响应体。
 *
 * <p>所有 Controller 和 GlobalErrorHandler 都使用此结构，保证下游客户端拿到一致的 JSON。</p>
 *
 * @param <T> data 字段泛型
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(
        int code,
        String message,
        String traceId,
        T data
) {

    /** 业务成功码 */
    public static final int SUCCESS = 200;

    /** 认证失败：未登录/Token 无效/签名错误 */
    public static final int UNAUTHORIZED = 401;

    /** 授权失败：无角色权限 */
    public static final int FORBIDDEN = 403;

    /** 限流 */
    public static final int TOO_MANY_REQUESTS = 429;

    /** 服务内部错误 */
    public static final int INTERNAL_ERROR = 500;

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(SUCCESS, "ok", TraceIdHolder.get(), data);
    }

    public static ApiResponse<Void> ok() {
        return new ApiResponse<>(SUCCESS, "ok", TraceIdHolder.get(), null);
    }

    public static ApiResponse<Void> fail(int code, String message) {
        return new ApiResponse<>(code, message, TraceIdHolder.get(), null);
    }

    public static ApiResponse<Void> fail(GatewayException ex) {
        return new ApiResponse<>(ex.getCode(), ex.getMessage(), TraceIdHolder.get(), null);
    }
}
