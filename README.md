# api-gateway-auth

> **轻量、自研、可控的 API 网关 —— 把应用内安全提升到网关层**

[![Java](https://img.shields.io/badge/Java-17-blue)](https://adoptium.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.2.5-brightgreen)](https://spring.io/)
[![License](https://img.shields.io/badge/License-MIT-yellow.svg)](./LICENSE)
[![Tests](https://img.shields.io/badge/Tests-12%2B-green)](./src/test/java/)

一款用于简历展示的开源 API 网关项目，技术栈：**Spring Cloud Gateway + JWT + Redis + MyBatis-Plus + MySQL + JUnit5 + Testcontainers**。

业务服务**零侵入**接入 —— 只需把业务服务注册到 Gateway Route，即可自动获得统一认证、RBAC 授权、限流、防重放、签名校验、敏感头过滤、TraceId 透传等安全能力。

---

---

## 🛡️ 实测运行效果

为了让项目具备真实的工程说服力，我在本地环境（IDEA + MySQL + Redis）进行了完整的安全拦截测试与 JMeter 性能压测。

### 1. 安全过滤器链实测

| 1. 登录获取 Token | 2. 越权访问拦截 (403) | 3. 时间窗过期拦截 (401) |
| :---: | :---: | :---: |
| ![登录](docs/images/01-login-success.png) | ![越权](docs/images/02-rbac-blocked.png) | ![过期](docs/images/03-timestamp-expired.png) |
| 数据库校验通过，成功签发 JWT | RBAC 过滤器生效，无角色被拒 | 防重放时间窗生效，过期签名被拒 |

### 2. JMeter 性能压测结果

使用 JMeter 对网关进行 50 并发（5000 请求）压测，测试纯路由转发性能：

- **吞吐量 (QPS)**：**1712.9 / sec**
- **P99 延迟**：**40 ms**
- **异常率**：**0.00%**

*(详细压测环境与瓶颈分析请见 [压测报告](docs/benchmark.md))*

![JMeter 压测](docs/images/04-benchmark-result.png)

---

## ✨ 功能特性（9 条）

| # | 特性 | 实现方式 |
|---|---|---|
| 1 | **JWT 认证** | 签发 / 校验 / 刷新 / 登出；Bearer Token 提取；签名 + 过期校验；userId、roles 写入请求头透传下游 |
| 2 | **JWT 防重放** | Token 带 `jti` 唯一 ID；登出/强制失效时 jti 写入 Redis 黑名单，**TTL = Token 剩余有效期**，自动清理 |
| 3 | **RBAC 接口级授权** | 基于 Route metadata（`required-roles`）做角色 OR 校验；未授权返回 403；白名单接口（登录/刷新/健康检查）跳过 |
| 4 | **多维度限流** | Redis + **Lua 令牌桶**保证原子性；按 **userId / 接口 path / IP** 三维度联合限流；超限返回 429 + `Retry-After` 响应头 |
| 5 | **请求签名校验** | HMAC-SHA256(appSecret, method+path+timestamp+nonce+bodyHash)；时间窗 ±5min；nonce SET NX 防重放 |
| 6 | **敏感 Header 过滤** | 移除客户端伪造的 `X-User-Id / X-Internal-*` 等内部头，由网关注入唯一可信值 |
| 7 | **TraceId 透传** | 无则生成、有则透传，写 MDC + 响应头 `X-Trace-Id`；请求结束 `doFinally` 清理，防线程池串扰 |
| 8 | **统一异常与响应** | 所有错误走 `ApiResponse {code, message, traceId, data}`；认证 401 / 授权 403 / 限流 429 / 签名失败 401 |
| 9 | **明确的全局过滤器链** | TraceId(-100) → Auth(-90) → ReplayProtect(-80) → Rbac(-70) → RateLimit(-60) → SignVerify(-50) → SensitiveHeader(-40) |

---

## 🏗️ 架构总览

```mermaid
flowchart LR
    Client["客户端"] -->|"请求"| GW["API Gateway<br/>:8080"]
    GW --> FC["全局过滤器链"]
    FC --> T1["① TraceIdFilter<br/>order=-100"]
    T1 --> T2["② AuthGlobalFilter<br/>order=-90"]
    T2 --> T3["③ ReplayProtectFilter<br/>order=-80"]
    T3 --> T4["④ RbacAuthFilter<br/>order=-70"]
    T4 --> T5["⑤ RateLimitFilter<br/>order=-60"]
    T5 --> T6["⑥ SignVerifyFilter<br/>order=-50"]
    T6 --> T7["⑦ SensitiveHeaderFilter<br/>order=-40"]
    T7 --> Down["下游业务服务<br/>（零侵入）"]

    subgraph Redis["Redis"]
        BL["jti 黑名单<br/>动态 TTL"]
        RL["rl:* 限流桶<br/>Lua 原子"]
        NO["sign:nonce:*<br/>防重放"]
    end
    subgraph MySQL["MySQL"]
        USER["sys_user<br/>BCrypt 密码"]
        ROLE["sys_role / sys_user_role"]
    end

    T2 -->|"读用户/角色"| MySQL
    T3 -->|"查 jti 黑名单"| Redis
    T5 -->|"Lua 令牌桶"| Redis
    T6 -->|"nonce SET NX"| Redis
```

---

## 🔑 核心流程时序

### 登录 → 访问 → 登出失效

```mermaid
sequenceDiagram
    participant C as 客户端
    participant G as Gateway
    participant R as Redis
    participant M as MySQL

    C->>G: POST /auth/login {username,password}
    G->>M: SELECT * FROM sys_user WHERE username=?
    M-->>G: 返回 user + BCrypt 密码
    G->>G: BCryptPasswordEncoder.matches()
    G->>M: SELECT roles FROM sys_user_role
    G->>G: 签发 Access Token(jti=uuid, roles) + Refresh Token(jti=uuid)
    G-->>C: 200 {accessToken, refreshToken, roles, ...}

    C->>G: GET /api/order (Authorization: Bearer xxx)
    G->>G: 过滤器链：TraceId → Auth(解析JWT) → ReplayProtect
    G->>R: EXISTS jwt:bl:{jti}
    R-->>G: 不存在 → 放行
    G->>G: RbacAuthFilter(required-roles=ROLE_USER ✓)
    G->>R: Lua 令牌桶 tryAcquire
    R-->>G: allowed=1
    G->>G: SignVerifyFilter / SensitiveHeaderFilter
    G->>Down: 转发下游（透传 X-User-Id / X-Roles）
    Down-->>G: 200
    G-->>C: 200

    Note over C,G: 用户登出

    C->>G: POST /auth/logout
    G->>G: parseAllowExpired(Access Token) → 算 remaining TTL
    G->>R: SET jwt:bl:{jti} 1 EX {remainingTtl}
    G->>R: SET jwt:bl:{refreshJti} 1 EX {remainingTtl}
    G-->>C: 200

    Note over C,G: 再次用同 Token 访问

    C->>G: GET /api/order (同样 Authorization)
    G->>R: EXISTS jwt:bl:{jti}
    R-->>G: 已存在
    G-->>C: 401 {code:401, message:"Token has been revoked", traceId}
```

---

## 🚀 快速开始

### 方式一：docker-compose 一键启动

```bash
# 0. [必须] 在项目根目录创建 .env，显式传入两个密钥（无 fallback，启动时强制校验）
#    JWT_SECRET 长度 ≥ 32 字节；SIGN_APP_SECRET 长度 ≥ 16 字节
cat > .env << 'EOF'
JWT_SECRET=your-strong-jwt-secret-at-least-32-bytes-minimum!!
SIGN_APP_SECRET=your-signing-secret-key-please-change-it-now
EOF

# 1. 构建镜像并启动（MySQL + Redis + Gateway）
docker compose up -d --build

# 2. 查看日志
docker compose logs -f gateway

# 3. 登录（演示账号 admin / admin123）
curl -X POST http://localhost:8080/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"admin123"}'

# 4. 拿 Token 访问需 ROLE_USER 的接口（演示路由 httpbin.org）
TOKEN=eyJhbGci...
curl -X POST http://localhost:8080/api/order \
  -H "Authorization: Bearer $TOKEN" \
  -d '{"hello":"world"}'

# 5. 登出后同 Token 立即失效
curl -X POST http://localhost:8080/auth/logout \
  -H "Authorization: Bearer $TOKEN"

curl -X POST http://localhost:8080/api/order \
  -H "Authorization: Bearer $TOKEN"
# → 401 {code:401, message:"Token has been revoked"}
```

### 方式二：本地开发启动

```bash
# 1. 起 Redis 和 MySQL（任选 Docker 或本地安装）
docker run -d -p 6379:6379 redis:7-alpine
docker run -d -p 3306:3306 -e MYSQL_ROOT_PASSWORD=root \
  -v $(pwd)/sql/init.sql:/docker-entrypoint-initdb.d/init.sql mysql:8

# 2. [必须] 设置两个密钥（application.yml 无 fallback，启动时 @PostConstruct 校验）
export JWT_SECRET=your-strong-jwt-secret-at-least-32-bytes-minimum!!
export SIGN_APP_SECRET=your-signing-secret-key-please-change-it-now

# 3. 启动网关（dev profile，本地 DB/Redis）
java -jar target/api-gateway-auth.jar --spring.profiles.active=dev
# 或：
mvn spring-boot:run -Dspring-boot.run.profiles=dev

# 4. 健康检查
curl http://localhost:8080/actuator/health
```

---

## 📖 限流与防重放原理

### Lua 令牌桶（原子限流）

```lua
-- KEYS[1] = bucketKey (如 rl:ip:127.0.0.1)
-- ARGV = capacity, refillRate, nowMillis

exists = EXISTS bucketKey
if exists == 0 then
    tokens = capacity        -- 首次满桶起步
    lastRefill = nowMillis
else
    tokens, lastRefill = HMGET bucketKey
end

-- 时间差补 token
elapsed = (nowMillis - lastRefill) / 1000
tokens = min(capacity, tokens + elapsed * refillRate)

if tokens >= 1 then
    tokens = tokens - 1      -- 消费 1 个
    EXPIRE bucketKey, ceil(capacity/refillRate) + 60
    return {1, 0}            -- 放行
else
    retryAfter = ceil((1 - tokens) / refillRate)
    EXPIRE bucketKey, ...
    return {0, retryAfter}   -- 限流，返回重试秒数
end
```

**设计要点**：
- **单次 Redis 往返**：读桶 → 补 token → 消费 → 写回全部在 Lua 中完成，避免 "先查后写" 并发击穿
- **兜底 TTL**：僵尸 key = `capacity/refillRate + 60s` 自动清理
- **多维度联合**：userId + IP + path 任一触发即 429

### 防重放（双重保护）

```mermaid
sequenceDiagram
    participant C as 客户端
    participant G as SignVerifyFilter
    participant R as Redis

    C->>G: method + path + timestamp + nonce + body + signature
    G->>G: timestamp 校验（|now - ts| ≤ 300s）
    G->>R: SETNX sign:nonce:{nonce} 1 EX 300
    alt SETNX 返回 OK (1)
        R-->>G: 未重放
        G->>G: 计算期望签名 → 恒定时间比对
        G->>G: OK → 放行
    else SETNX 返回 nil (0)
        R-->>G: 重放攻击！
        G-->>C: 401 Duplicate nonce
    end
```

---

## 📁 目录结构

```
api-gateway-auth/
├── pom.xml                          # Maven 单模块
├── Dockerfile                       # 多阶段构建（非 root）
├── docker-compose.yml               # Redis + MySQL + Gateway 一键启动
├── LICENSE                          # MIT
├── CHANGELOG.md                     # Keep a Changelog
├── README.md                        # 本文件
├── .gitignore
├── .trae/rules/project_rules.md     # Trae 项目规则
├── sql/
│   └── init.sql                     # 建库建表 + 演示数据
├── scripts/
│   ├── start.sh                     # 一键启动
│   └── test-rate-limit.sh           # 限流压测脚本
├── docs/
│   ├── architecture.md              # 过滤器链 mermaid 图
│   ├── api.md                       # 认证接口文档
│   └── deploy.md                    # 部署指南
├── src/main/java/com/example/gateway/
│   ├── GatewayApplication.java      # 启动类
│   ├── auth/                        # JwtService / TokenBlacklist / AuthController / UserMapper
│   ├── filter/                      # 7 个 GlobalFilter（TraceId/Auth/ReplayProtect/Rbac/RateLimit/SignVerify/SensitiveHeader）
│   ├── rbac/                        # RoleConstants + RbacChecker
│   ├── ratelimit/                   # RateLimiter（调用 DefaultRedisScript）
│   ├── sign/                        # SignVerifier（HMAC-SHA256）
│   ├── config/                      # JwtProperties / RateLimitProperties / SignProperties / RedisConfig
│   └── common/                      # ApiResponse / GatewayException / GlobalErrorHandler / TraceIdHolder
├── src/main/resources/
│   ├── application.yml              # 主配置
│   ├── application-dev.yml          # 本地开发覆盖
│   └── lua/rate_limit.lua           # 令牌桶 Lua 脚本
└── src/test/java/com/example/gateway/
    ├── JwtServiceTest.java          # 12 tests, 全绿 ✅
    ├── TokenBlacklistTest.java      # Testcontainers Redis
    ├── RateLimiterTest.java         # Testcontainers Redis + 真 Lua ✅
    └── SignVerifyTest.java          # Testcontainers Redis
```

---

## 🎯 简历亮点（可直接粘贴）

1. **自研轻量 API 网关**：基于 Spring Cloud Gateway 全局过滤器链实现统一认证鉴权（**JWT 双 Token + Redis 黑名单动态 TTL 防重放**）、RBAC 接口级授权、多维度 Redis + **Lua 原子令牌桶限流**（userId/IP/path 三维度）、HMAC-SHA256 请求签名校验（时间窗 + nonce SET NX），不引入 Spring Security 全家桶，业务服务零侵入接入。

2. **高安全设计**：黑名单 TTL 动态计算（Token 剩余有效期，Redis 自动清理无需定时任务）；敏感 Header 移除伪造值后由网关注入唯一可信版本；签名恒定时间比对防时序攻击；TraceId 在 `doFinally` 中清理防 EventLoop 线程池串扰；密钥强制从环境变量注入（启动时 `@PostConstruct` 校验长度 ≥ 32/16 字节，不配或过短直接拒绝启动），禁止硬编码 fallback。

3. **工程化完备**：Maven 单模块 2000+ 行精简代码，Testcontainers 起真实 Redis 覆盖 JwtService / TokenBlacklist / RateLimiter / SignVerifier 核心类单元测试（**Lua 脚本不 Mock 直接执行**），Docker Compose 一键启动，多阶段 Dockerfile 非 root 用户运行，BCrypt cost=12 密码哈希。

4. **统一异常与响应**：认证 401 / 授权 403 / 限流 429（带 Retry-After 响应头）/ 签名失败 401 全走 `ApiResponse {code, message, traceId, data}`，TraceId 通过 MDC + ThreadLocal 双写贯穿全链路，日志 pattern 自动取 traceId。

---

## 📚 相关文档

- [部署指南](docs/deploy.md) — docker-compose 一键部署 + 本地开发 + 配置项说明 + FAQ
- [接口文档](docs/api.md) — login / refresh / logout 请求响应示例 + 错误码表
- [架构设计](docs/architecture.md) — 过滤器链顺序图 + 限流令牌桶示意

---

## 📄 License

[MIT](./LICENSE) — 自由使用、修改、分发。

**致谢**：Spring Cloud Gateway / JJWT / MyBatis-Plus / Testcontainers / Hutool 等开源社区。
