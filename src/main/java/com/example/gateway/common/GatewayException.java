package com.example.gateway.common;

/**
 * 网关统一业务异常。
 *
 * <p>过滤器链各环节（Auth / Rbac / RateLimit / SignVerify / ReplayProtect）统一抛此异常，
 * 由 {@link GlobalErrorHandler} 转换为 {@link ApiResponse} JSON。</p>
 */
public class GatewayException extends RuntimeException {

    private final int code;

    public GatewayException(int code, String message) {
        super(message);
        this.code = code;
    }

    /** 认证失败（401） */
    public static GatewayException unauthorized(String msg) {
        return new GatewayException(ApiResponse.UNAUTHORIZED, msg);
    }

    /** 授权失败（403） */
    public static GatewayException forbidden(String msg) {
        return new GatewayException(ApiResponse.FORBIDDEN, msg);
    }

    /** 限流（429） */
    public static GatewayException tooManyRequests(String msg) {
        return new GatewayException(ApiResponse.TOO_MANY_REQUESTS, msg);
    }

    public int getCode() {
        return code;
    }
}
