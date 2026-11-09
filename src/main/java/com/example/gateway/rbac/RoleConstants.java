package com.example.gateway.rbac;

/**
 * 角色常量 —— 集中管理所有角色编码。
 *
 * <p>配合数据库演示数据 admin / user 两个角色使用。</p>
 */
public final class RoleConstants {

    private RoleConstants() {
    }

    /** 超级管理员 */
    public static final String ROLE_ADMIN = "ROLE_ADMIN";

    /** 普通用户 */
    public static final String ROLE_USER = "ROLE_USER";

    /** 是否为任意管理员（预留，未来扩展角色用） */
    public static boolean isAdmin(String role) {
        return ROLE_ADMIN.equals(role);
    }
}
