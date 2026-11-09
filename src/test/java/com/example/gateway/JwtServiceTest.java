package com.example.gateway;

import com.example.gateway.auth.JwtConstants;
import com.example.gateway.auth.JwtService;
import com.example.gateway.auth.JwtService.JwtValidationException;
import com.example.gateway.config.JwtProperties;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * JwtService 单元测试。
 *
 * <p>不依赖 Redis / DB，纯 JWT 编解码逻辑。</p>
 */
@DisplayName("JwtService")
class JwtServiceTest {

    private JwtService jwtService;

    @BeforeEach
    void setUp() {
        JwtProperties props = new JwtProperties();
        props.setSecret("test-secret-key-with-32-bytes-minimum-for-hs256-signing!");
        props.setAccessTtlSeconds(10);  // 10s 便于测试过期
        props.setRefreshTtlSeconds(20);
        props.setIssuer("test-issuer");
        jwtService = new JwtService(props);
    }

    // ========== Access Token ==========

    @Nested
    @DisplayName("签发 Access Token")
    class IssueAccessToken {

        @Test
        @DisplayName("正常签发 - 携带 roles")
        void ok() {
            String token = jwtService.issueAccessToken("1", "alice",
                    List.of("ROLE_USER", "ROLE_ADMIN"));
            assertNotNull(token);
            Claims claims = jwtService.parse(token);
            assertEquals("1", claims.getSubject());
            assertEquals("alice", claims.get(JwtConstants.CLAIM_USERNAME, String.class));
            assertEquals(List.of("ROLE_USER", "ROLE_ADMIN"),
                    claims.get(JwtConstants.CLAIM_ROLES, List.class));
            assertTrue(jwtService.isAccessToken(claims));
        }

        @Test
        @DisplayName("roles 为 null 时兜底空列表")
        void nullRoles() {
            String token = jwtService.issueAccessToken("1", "alice", null);
            Claims claims = jwtService.parse(token);
            assertTrue(((List<?>) claims.get(JwtConstants.CLAIM_ROLES, List.class)).isEmpty());
        }
    }

    // ========== Refresh Token ==========

    @Nested
    @DisplayName("签发 Refresh Token")
    class IssueRefreshToken {

        @Test
        @DisplayName("不携带权限信息，仅 userId + jti + type=refresh")
        void ok() {
            String token = jwtService.issueRefreshToken("1");
            Claims claims = jwtService.parse(token);
            assertEquals("1", claims.getSubject());
            assertTrue(jwtService.isRefreshToken(claims));
            // 关键：Refresh 不携带 username / roles
            assertNull(claims.get(JwtConstants.CLAIM_USERNAME, String.class));
            assertNull(claims.get(JwtConstants.CLAIM_ROLES, List.class));
        }
    }

    // ========== Token 类型混淆 ==========

    @Nested
    @DisplayName("Token 类型校验")
    class TypeCheck {

        @Test
        @DisplayName("Access Token 不被误判为 Refresh")
        void accessNotRefresh() {
            String access = jwtService.issueAccessToken("1", "a", List.of("ROLE_USER"));
            Claims claims = jwtService.parse(access);
            assertTrue(jwtService.isAccessToken(claims));
            assertFalse(jwtService.isRefreshToken(claims));
        }

        @Test
        @DisplayName("Refresh Token 不被误判为 Access")
        void refreshNotAccess() {
            String refresh = jwtService.issueRefreshToken("1");
            Claims claims = jwtService.parse(refresh);
            assertTrue(jwtService.isRefreshToken(claims));
            assertFalse(jwtService.isAccessToken(claims));
        }
    }

    // ========== 签名/密钥 ==========

    @Nested
    @DisplayName("签名校验")
    class Signature {

        @Test
        @DisplayName("密钥不匹配 → 抛 JwtValidationException")
        void wrongSecret() {
            String token = jwtService.issueAccessToken("1", "a", List.of("ROLE_USER"));
            JwtProperties wrong = new JwtProperties();
            wrong.setSecret("wrong-secret-key-with-32-bytes-too-for-hs256-signing!!");
            wrong.setAccessTtlSeconds(10);
            wrong.setIssuer("test-issuer");
            JwtService another = new JwtService(wrong);
            assertThrows(JwtValidationException.class, () -> another.parse(token));
        }
    }

    // ========== 过期边界 ==========

    @Nested
    @DisplayName("过期边界")
    class Expiration {

        @Test
        @DisplayName("过期前 1 秒 → 仍有效")
        void beforeExpire() throws InterruptedException {
            String token = jwtService.issueAccessToken("1", "a", List.of("ROLE_USER"));
            // access ttl=10s, 等 9s 仍然有效
            Thread.sleep(9000);
            assertDoesNotThrow(() -> jwtService.parse(token));
        }

        @Test
        @DisplayName("过期后 1 秒 → 抛 JwtValidationException")
        void afterExpire() throws InterruptedException {
            String token = jwtService.issueAccessToken("1", "a", List.of("ROLE_USER"));
            Thread.sleep(11000);
            assertThrows(JwtValidationException.class, () -> jwtService.parse(token));
        }

        @Test
        @DisplayName("过期 Token 可被 parseAllowExpired 解析（用于黑名单 TTL 计算）")
        void allowExpiredForBlacklist() throws InterruptedException {
            String token = jwtService.issueAccessToken("1", "a", List.of("ROLE_USER"));
            Thread.sleep(11000);
            Claims claims = jwtService.parseAllowExpired(token);
            assertNotNull(claims);
            assertEquals("1", claims.getSubject());
            // remaining 应为 0 或负数（被 max(0,..) 兜底）
            assertTrue(jwtService.remainingSeconds(claims) <= 1);
        }

        @Test
        @DisplayName("remainingSeconds 正常返回剩余秒数")
        void remainingOk() {
            String token = jwtService.issueAccessToken("1", "a", List.of("ROLE_USER"));
            Claims claims = jwtService.parse(token);
            long remaining = jwtService.remainingSeconds(claims);
            assertTrue(remaining > 0 && remaining <= 10);
        }
    }

    // ========== 非法输入 ==========

    @Nested
    @DisplayName("非法输入")
    class Invalid {

        @Test
        @DisplayName("空 Token → 抛异常")
        void empty() {
            assertThrows(JwtValidationException.class, () -> jwtService.parse(null));
            assertThrows(JwtValidationException.class, () -> jwtService.parse(""));
            assertThrows(JwtValidationException.class, () -> jwtService.parse("   "));
        }

        @Test
        @DisplayName("伪造 Token → 抛异常")
        void tampered() {
            assertThrows(JwtValidationException.class, () -> jwtService.parse("abc.def.ghi"));
        }
    }
}
