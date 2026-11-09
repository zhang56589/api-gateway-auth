package com.example.gateway.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 网关层全局异常处理。
 *
 * <p>注意：Spring Cloud Gateway 是 WebFlux 响应式栈，GlobalFilter 里的异常不会走到此处——
 * 那部分通过 {@code FilterServer} 的错误处理器单独转 JSON。
 * 本类仅兜底 {@link AuthController} 这类 Controller 层。</p>
 */
@RestControllerAdvice
public class GlobalErrorHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalErrorHandler.class);

    @ExceptionHandler(GatewayException.class)
    public ApiResponse<Void> handleGateway(GatewayException ex) {
        log.warn("[gateway] GatewayException code={} msg={}", ex.getCode(), ex.getMessage());
        return ApiResponse.fail(ex);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ApiResponse<Void> handleIllegal(IllegalArgumentException ex) {
        log.warn("[gateway] IllegalArgumentException msg={}", ex.getMessage());
        return ApiResponse.fail(ApiResponse.UNAUTHORIZED, ex.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ApiResponse<Void> handleOther(Exception ex) {
        log.error("[gateway] Unexpected error", ex);
        return ApiResponse.fail(ApiResponse.INTERNAL_ERROR, "Internal server error");
    }
}
