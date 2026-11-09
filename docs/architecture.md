---

## 架构设计

### 过滤器链执行顺序

```mermaid
flowchart TD
    subgraph "请求进入 Gateway"
        Start[请求到达]
    end

    subgraph "全局过滤器链 (按 order 升序执行)"
        direction TB
        F1["① TraceIdFilter<br/>order = -100<br/>生成/透传 TraceId<br/>写 MDC + ThreadLocal"]
        F2["② AuthGlobalFilter<br/>order = -90<br/>白名单跳过<br/>Bearer JWT 解析<br/>写入 X-User-Id / X-Roles"]
        F3["③ ReplayProtectFilter<br/>order = -80<br/>Redis EXISTS jwt:bl:{jti}<br/>黑名单则 401"]
        F4["④ RbacAuthFilter<br/>order = -70<br/>读 Route.metadata.required-roles<br/>OR 语义校验"]
        F5["⑤ RateLimitFilter<br/>order = -60<br/>userId / IP / path 三维度<br/>Lua 原子令牌桶"]
        F6["⑥ SignVerifyFilter<br/>order = -50<br/>路由 sign-required=true<br/>HMAC-SHA256 验签"]
        F7["⑦ SensitiveHeaderFilter<br/>order = -40<br/>移除客户端伪造 X-User-Id / X-Internal-*<br/>重写网关注入的可信头"]
    end

    subgraph "网关路由 + 转发"
        R{Gateway Route<br/>匹配 uri}
        Forward["转发到下游服务<br/>（透传 X-User-Id / X-Roles / X-Trace-Id）"]
    end

    Start --> F1 --> F2
    F2 -- 白名单 --> R
    F2 -- 已认证 --> F3 --> F4 --> F5 --> F6 --> F7 --> R --> Forward
```

### 限流令牌桶示意

```mermaid
flowchart LR
    subgraph Redis["Redis Hash Key<br/>rl:{dimension}:{value}"]
        Tokens["tokens<br/>当前 token 数"]
        Last["lastRefill<br/>上次补充时间戳(ms)"]
    end

    subgraph LuaScript["Lua 原子操作"]
        Read["① 读桶状态 / 首次初始化"]
        Refill["② 时间差 → 补充 token<br/>tokens = min(capacity, tokens + elapsed*refillRate)"]
        Consume{"③ 消费 1 个"}
        Write["④ 写回 tokens / lastRefill<br/>EXPIRE 兜底 TTL"]
    end

    Read --> Refill --> Consume
    Consume -- "≥ 1" --> Write --> PASS["allowed=1 放行"]
    Consume -- "< 1" --> BLOCK["allowed=0 限流<br/>retryAfter = ⌈(1-tokens)/refillRate⌉"]

    Redis --> LuaScript --> Passed{返回 2 值列表}
    PASS --> Passed
    BLOCK --> Passed
```

### 防重放时序

```mermaid
sequenceDiagram
    participant C as 客户端
    participant G as ReplayProtectFilter
    participant S as SignVerifyFilter
    participant R as Redis

    Note over C,R: ---- JWT Token 防重放 ----
    C->>G: 带 Authorization: Bearer xxx
    G->>R: EXISTS jwt:bl:{jti}
    R-->>G: 不存在 → 放行
    C->>G: (登出后再次访问同一 Token)
    Note over R: 登出流程已写入 SET jwt:bl:{jti} ... EX TTL
    G->>R: EXISTS jwt:bl:{jti}
    R-->>G: 已存在
    G-->>C: 401 {code:401, message:"Token has been revoked"}

    Note over C,R: ---- 请求 nonce 防重放 ----
    C->>S: 第一次请求 (nonce=n-001)
    S->>R: SETNX sign:nonce:n-001 1 EX 300
    R-->>S: 1 → 放行
    C->>S: 第二次请求 (同样 nonce=n-001)
    S->>R: SETNX sign:nonce:n-001 1 EX 300
    R-->>S: nil → 已存在
    S-->>C: 401 Duplicate nonce (replay attack)
```
