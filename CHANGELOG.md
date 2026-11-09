---

## Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

### [Unreleased]

### [1.0.0] - 2026-11-09

#### Added
- 项目脚手架：Maven 单模块 Spring Boot 3.2.5 + Spring Cloud Gateway 2023.0.1 工程结构
- 统一响应模型 `ApiResponse {code, message, traceId, data}` 与 `GatewayException` 业务异常
- `GlobalErrorHandler` Controller 层全局异常兜底
- `TraceIdHolder` MDC + ThreadLocal 双写 TraceId 上下文
- JWT 服务 `JwtService`：签发 Access/Refresh 双 Token、签名校验、`parseAllowExpired` 黑名单场景、`remainingSeconds` 动态 TTL 计算
- Token 黑名单 `TokenBlacklist`：Redis Hash，动态 TTL = Token 剩余有效期，自动过期
- 认证 Controller `AuthController`：login（BCrypt 密码校验）、refresh（Refresh Token 一次性使用）、logout（双 Token 黑名单）
- MyBatis-Plus User 实体 + UserMapper，sys_user / sys_role / sys_user_role 数据库模型
- RBAC 接口级授权：`RbacAuthFilter` + `RbacChecker`，基于 Route metadata `required-roles` OR 语义校验
- 多维度令牌桶限流：`RateLimitFilter` 按 userId / IP / path 三维度联合检查，调用 `RateLimiter` 执行 Redis + Lua 原子操作
- Lua 令牌桶脚本 `rate_limit.lua`：原子执行读桶 → 补 token → 消费 → 写回 → TTL 兜底
- 请求签名校验 `SignVerifyFilter` + `SignVerifier`：HMAC-SHA256 + Base64；时间窗 ±300s；nonce SET NX 防重放 + TTL 300s；空 body 兜底 SHA256("")；恒定时间比对防时序攻击
- 敏感 Header 过滤 `SensitiveHeaderFilter`：移除客户端伪造的 `X-User-Id` / `X-Roles` / `X-Trace-Id` / `X-Internal-*`，从 `exchange.attributes` 重写可信值
- 7 个 GlobalFilter 构成完整过滤器链：TraceId(-100) → Auth(-90) → ReplayProtect(-80) → Rbac(-70) → RateLimit(-60) → SignVerify(-50) → SensitiveHeader(-40)
- `RedisConfig` 启动时校验 JWT 密钥 ≥ 32 字节、注册 `DefaultRedisScript` Lua Bean
- `application.yml` 主配置 + `application-dev.yml` 本地覆盖
- 4 个单元测试（含 Testcontainers Redis 真环境）：`JwtServiceTest`（12 tests 全绿）、`TokenBlacklistTest`、`RateLimiterTest`、`SignVerifyTest`
- `sql/init.sql`：建库 `gateway_auth` + 4 张表 + 演示数据（admin/admin123 → ROLE_ADMIN、user/user123 → ROLE_USER，BCrypt cost=12）
- `docker-compose.yml`：Redis 7 + MySQL 8（自动挂载 init.sql）+ Gateway 一键启动
- 多阶段 Dockerfile（maven:3.9-eclipse-temurin-17 → eclipse-temurin:17-jre，非 root 用户 `spring`)
- 文档：README.md / docs/deploy.md / docs/api.md / docs/architecture.md（均含 mermaid 图）

#### Security
- 所有敏感密钥（JWT_SECRET / SIGN_APP_SECRET / DB_PASSWORD / REDIS_PASSWORD）走环境变量注入，禁止硬编码
- 日志 pattern 不包含 Token 明文、密码、签名原文、完整 Authorization 头
- Redis 黑名单 TTL 动态计算，绝不限定过期上限；SET NX 替代 SETEX 实现 nonce 防重放
- 敏感 Header 先全部移除再重写可信值，防止客户端伪造污染
- JWT 强制 Access/Refresh 类型区分，Refresh 不含权限信息仅用于换发

#### Changed
- （首版，无变更项）

#### Fixed
- （首版，无修复项）

#### Known Limitations
- `docker-compose.yml` 中 MySQL root 密码当前为明文占位（`MYSQL_ROOT_PASSWORD: root`），生产环境必须通过 `.env` 覆盖
- Demo 路由 `order-service` / `admin-service` 当前用 httpbin.org 作为占位，需替换为真实下游服务 uri
- 过滤器链中 `SignVerifyFilter` 当前约定客户端预计算 bodyHash 放 `X-Body-Hash` 头（避免 WebFlux body 一次性消费问题），后续可按需增加 body 读回能力
