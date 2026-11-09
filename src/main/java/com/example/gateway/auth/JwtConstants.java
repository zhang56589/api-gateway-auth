package com.example.gateway.auth;

/**
 * JWT 相关常量。
 *
 * <p>集中管理所有 JWT claim 名称、请求头、Token 类型等魔法值。</p>
 */
public final class JwtConstants {

    private JwtConstants() {
    }

    /** Authorization 头 */
    public static final String AUTHORIZATION_HEADER = "Authorization";

    /** Bearer 前缀 */
    public static final String BEARER_PREFIX = "Bearer ";

    /** Access Token 类型 */
    public static final String TYPE_ACCESS = "access";

    /** Refresh Token 类型 */
    public static final String TYPE_REFRESH = "refresh";

    /** ========== 下游透传请求头（白名单，允许下游信任） ========== */

    /** 用户 ID */
    public static final String HEADER_USER_ID = "X-User-Id";

    /** 用户名 */
    public static final String HEADER_USERNAME = "X-Username";

    /** 角色列表（逗号分隔） */
    public static final String HEADER_ROLES = "X-Roles";

    /** Token 类型 */
    public static final String HEADER_TOKEN_TYPE = "X-Token-Type";

    /** TraceId */
    public static final String HEADER_TRACE_ID = "X-Trace-Id";

    /** ========== JWT Claim 名称 ========== */

    public static final String CLAIM_TYPE = "type";
    public static final String CLAIM_ROLES = "roles";
    public static final String CLAIM_USER_ID = "userId";
    public static final String CLAIM_USERNAME = "username";
}
