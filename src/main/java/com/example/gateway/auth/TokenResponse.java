package com.example.gateway.auth;

import java.util.List;

/** 登录/刷新响应 DTO。 */
public record TokenResponse(
        String accessToken,
        String refreshToken,
        long accessTtlSeconds,
        long refreshTtlSeconds,
        String tokenType,
        Long userId,
        String username,
        List<String> roles
) {
}
