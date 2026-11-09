---

## 认证接口

### 1. POST /auth/login

**请求头**：`Content-Type: application/json`

**请求体**：

```json
{
  "username": "admin",
  "password": "admin123"
}
```

**成功响应 (200)**：

```json
{
  "code": 200,
  "message": "ok",
  "traceId": "a1b2c3d4e5f6",
  "data": {
    "accessToken": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
    "refreshToken": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
    "accessTtlSeconds": 1800,
    "refreshTtlSeconds": 604800,
    "tokenType": "Bearer",
    "userId": 1,
    "username": "admin",
    "roles": ["ROLE_ADMIN"]
  }
}
```

**演示账号**：

| 用户名 | 明文密码 | 角色 |
|---|---|---|
| admin | admin123 | ROLE_ADMIN |
| user | user123 | ROLE_USER |

**失败响应示例**（密码错误）：

```json
{
  "code": 401,
  "message": "Invalid username or password",
  "traceId": "b2c3d4e5f6a1",
  "data": null
}
```

---

### 2. POST /auth/refresh

用 Refresh Token 换发新的 Access Token（同时轮换 Refresh Token，旧 Refresh 入黑名单）。

**请求方式**（三种任选其一）：

| 方式 | 位置 | 示例 |
|---|---|---|
| Authorization 头 | Bearer Token | `Authorization: Bearer eyJhbG...` |
| 查询参数 | refreshToken | `?refreshToken=eyJhbG...` |
| 请求体 JSON | refreshToken | `{"refreshToken":"eyJhbG..."}` |

**成功响应 (200)**：格式同 login。

**失败响应**（Refresh Token 已被撤销）：

```json
{
  "code": 401,
  "message": "Refresh token revoked",
  "traceId": "c3d4e5f6a1b2",
  "data": null
}
```

---

### 3. POST /auth/logout

将当前 Access Token + Refresh Token 同时加入 Redis 黑名单（TTL = 各自剩余有效期）。

**请求头**：`Authorization: Bearer {accessToken}`

**请求体**（可选）：携带 `refreshToken` 参数

**成功响应 (200)**：

```json
{
  "code": 200,
  "message": "ok",
  "traceId": "d4e5f6a1b2c3",
  "data": null
}
```

---

## 业务接口示例（转发下游）

### GET /api/order/{id}

**请求头**：

```
Authorization: Bearer {accessToken}
X-Trace-Id: {客户端可选透传}
X-Body-Hash: SHA256(empty)    ← 若路由 sign-required=true，需携带
X-Timestamp: 1699632000
X-Nonce: nonce-uuid-xxx
X-Signature: Base64(HMAC-SHA256(...))
```

**下游服务收到的头**（可信，来自网关解析）：

```
X-User-Id: 1
X-Username: admin
X-Roles: ROLE_ADMIN
X-Token-Type: access
X-Trace-Id: a1b2c3d4e5f6
```

---

## 错误码表

| HTTP | code | message | 场景 |
|---|---|---|---|
| 200 | 200 | ok | 成功 |
| 401 | 401 | Missing or malformed Authorization header | 未携带 Bearer Token |
| 401 | 401 | Token expired | Access Token 过期 |
| 401 | 401 | Token invalid: ... | 签名不匹配 / 格式错误 |
| 401 | 401 | Token has been revoked or logged out | Token 在黑名单 |
| 401 | 401 | Not an access token | 用 Refresh Token 当 Access 用 |
| 401 | 401 | SignVerify: Timestamp expired / Duplicate nonce / Signature verification failed | 签名校验失败 |
| 403 | 403 | Insufficient roles. Required: [...] | 角色不满足 |
| 403 | 403 | Account is disabled | 账号禁用 |
| 429 | 429 | Rate limit exceeded. Retry after {N} seconds | 限流 |
| 500 | 500 | Internal server error | 未知异常 |

---

## 限流触发时的响应

```
HTTP/1.1 429 Too Many Requests
Retry-After: 5
Content-Type: application/json
X-Trace-Id: e5f6a1b2c3d4

{
  "code": 429,
  "message": "Rate limit exceeded. Retry after 5 seconds",
  "traceId": "e5f6a1b2c3d4",
  "data": null
}
```
