-- ============================================================
-- api-gateway-auth 数据库初始化脚本
-- 字符集: utf8mb4
-- 引擎: InnoDB
-- 演示账号（密码为 BCrypt cost=12 哈希，Hutool BCrypt / Spring BCryptPasswordEncoder 兼容）：
--   admin  / admin123   → ROLE_ADMIN
--   user   / user123    → ROLE_USER
-- ============================================================

CREATE DATABASE IF NOT EXISTS `gateway_auth`
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_unicode_ci;

USE `gateway_auth`;

-- ============================================================
-- 1. 用户表
-- ============================================================
DROP TABLE IF EXISTS `sys_user`;
CREATE TABLE `sys_user` (
    `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '用户ID',
    `username`      VARCHAR(64)     NOT NULL                COMMENT '登录名',
    `password_hash` VARCHAR(128)    NOT NULL                COMMENT 'BCrypt 密码哈希 (cost=12)',
    `status`        TINYINT         NOT NULL DEFAULT 0      COMMENT '0=正常 1=禁用',
    `created_at`    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_username` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户表';

-- ============================================================
-- 2. 角色表
-- ============================================================
DROP TABLE IF EXISTS `sys_role`;
CREATE TABLE `sys_role` (
    `id`         BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `role_code`  VARCHAR(64)     NOT NULL COMMENT '角色编码，如 ROLE_ADMIN',
    `role_name`  VARCHAR(64)     NOT NULL COMMENT '角色显示名',
    `created_at` DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_role_code` (`role_code`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色表';

-- ============================================================
-- 3. 用户-角色关联表
-- ============================================================
DROP TABLE IF EXISTS `sys_user_role`;
CREATE TABLE `sys_user_role` (
    `id`      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT UNSIGNED NOT NULL,
    `role_id` BIGINT UNSIGNED NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_user_role` (`user_id`, `role_id`),
    KEY `idx_role_id` (`role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户角色关联';

-- ============================================================
-- 4. 接口权限配置表（可选扩展：路径->角色映射）
-- ============================================================
DROP TABLE IF EXISTS `sys_api_permission`;
CREATE TABLE `sys_api_permission` (
    `id`           BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    `api_pattern`  VARCHAR(255)    NOT NULL COMMENT 'Ant风格路径匹配，如 /api/admin/**',
    `role_code`    VARCHAR(64)     NOT NULL COMMENT '所需角色编码',
    PRIMARY KEY (`id`),
    KEY `idx_api_pattern` (`api_pattern`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='接口权限配置（可选扩展）';

-- ============================================================
-- 演示数据
-- 密码 BCrypt cost=12:
--   admin123 -> $2a$12$9YWILOWxqYRjp49nIku2meK3Sfz/mTld8elI9ibnDAjrdBjkpprRi
--   user123  -> $2a$12$vbjJqKhrl3nYgbEi9/3ucO2EreH07Ti90Rc7OVBucKMI2XPQ4mmNm
-- ============================================================

INSERT INTO `sys_user` (`id`, `username`, `password_hash`, `status`) VALUES
    (1, 'admin', '$2a$12$9YWILOWxqYRjp49nIku2meK3Sfz/mTld8elI9ibnDAjrdBjkpprRi', 0),
    (2, 'user',  '$2a$12$vbjJqKhrl3nYgbEi9/3ucO2EreH07Ti90Rc7OVBucKMI2XPQ4mmNm', 0);

INSERT INTO `sys_role` (`id`, `role_code`, `role_name`) VALUES
    (1, 'ROLE_ADMIN', '超级管理员'),
    (2, 'ROLE_USER',  '普通用户');

INSERT INTO `sys_user_role` (`user_id`, `role_id`) VALUES
    (1, 1),   -- admin -> ROLE_ADMIN
    (2, 2);   -- user  -> ROLE_USER

INSERT INTO `sys_api_permission` (`api_pattern`, `role_code`) VALUES
    ('/api/admin/**', 'ROLE_ADMIN'),
    ('/api/order/**', 'ROLE_USER');
