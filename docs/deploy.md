---

## 部署指南

### 环境要求

| 组件 | 版本要求 |
|---|---|
| JDK | 17 或更高（建议 21 LTS） |
| Maven | 3.9+ |
| Docker | 24+（含 Compose v2）|
| Redis | 7.0+ |
| MySQL | 8.0+ |

---

## 方式一：docker-compose 一键部署

### 1. 准备环境变量

创建 `.env` 文件（可选，所有值在 docker-compose.yml 中已有默认）：

```bash
JWT_SECRET=please-change-this-to-a-very-strong-secret-key-256bits!!
SIGN_APP_SECRET=change-me-too-for-signing-please!!!!
MYSQL_ROOT_PASSWORD=rootpass123
REDIS_PASSWORD=
```

### 2. 启动

```bash
# Linux / macOS
docker compose up -d --build

# Windows PowerShell
docker compose up -d --build
```

**启动顺序**：`MySQL`（自动挂载 `sql/init.sql` 建库）→ `Redis` → `Gateway`（depends_on MySQL + Redis）

### 3. 查看服务状态

```bash
docker compose ps
docker compose logs -f gateway
```

### 4. 端口暴露

| 服务 | 宿主机端口 | 容器端口 |
|---|---|---|
| Gateway | 8080 | 8080 |
| MySQL | 3306 | 3306 |
| Redis | 6379 | 6379 |

### 5. 关闭

```bash
docker compose down          # 停止容器
docker compose down -v       # 同时删除 volume（清空 MySQL/Redis 数据）
```

---

## 方式二：本地开发启动

### 1. 起依赖（Docker）

```bash
# Redis
docker run -d --name redis-gw -p 6379:6379 redis:7-alpine

# MySQL + 自动初始化
docker run -d --name mysql-gw -p 3306:3306 \
  -e MYSQL_ROOT_PASSWORD=root \
  -v $(pwd)/sql/init.sql:/docker-entrypoint-initdb.d/init.sql \
  mysql:8
```

### 2. 编译

```bash
# PowerShell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21.0.10"
mvn.cmd clean package -DskipTests
```

### 3. 启动

```bash
java -jar target/api-gateway-auth.jar --spring.profiles.active=dev
# 或
mvn.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"
```

dev profile 覆盖的关键值（`application-dev.yml`）：

| 配置项 | dev 值 | 生产值 |
|---|---|---|
| `jwt.secret` | 弱密钥（仅本地测试）| 环境变量注入 |
| `spring.data.redis.host` | localhost | docker-compose 内部 `redis` |
| `spring.datasource.url` | localhost | docker-compose 内部 `mysql` |

---

## 配置项说明表（application.yml）

| 配置项 | 类型 | 默认值 | 说明 |
|---|---|---|---|
| `server.port` | int | 8080 | 网关监听端口 |
| `spring.data.redis.host` | String | localhost | Redis 主机 |
| `spring.data.redis.port` | int | 6379 | Redis 端口 |
| `spring.data.redis.password` | String | 空 | Redis 密码 |
| `spring.datasource.url` | String | - | MySQL 连接串 |
| `spring.datasource.username` | String | root | MySQL 用户 |
| `spring.datasource.password` | String | root | MySQL 密码 |
| `gateway.routes[*].metadata.required-roles` | String/List | - | 路由所需角色（OR 语义） |
| `gateway.routes[*].metadata.sign-required` | Boolean | false | 路由是否强制签名 |
| `jwt.secret` | String | - | **必填** JWT HMAC-SHA256 密钥，**长度必须 ≥ 32 字节** |
| `jwt.access-ttl-seconds` | long | 1800 | Access Token 有效期（秒），建议 1800~3600 |
| `jwt.refresh-ttl-seconds` | long | 604800 | Refresh Token 有效期（秒），建议 604800（7 天） |
| `jwt.whitelist` | List<String> | /auth/login 等 | 完全跳过认证的路径（支持 `/auth/**` 前缀） |
| `ratelimit.enabled` | Boolean | true | 限流总开关 |
| `ratelimit.per-user.capacity` | long | 50 | 每用户桶容量 |
| `ratelimit.per-ip.capacity` | long | 200 | 每 IP 桶容量 |
| `ratelimit.per-path.capacity` | long | 1000 | 每路径桶容量 |
| `sign.app-secret` | String | - | 签名密钥（生产环境必须改） |
| `sign.timestamp-window` | long | 300 | 签名时间窗（秒），±window 内有效 |
| `sign.nonce-ttl` | long | 300 | nonce 防重放 TTL（秒） |

---

## 常见问题排查

### Q1：Redis 连不上

**症状**：启动日志 `Unable to connect to Redis` / `RedisConnectionFailureException`

**排查**：
```bash
# Docker 环境
docker compose logs redis
docker compose exec redis redis-cli ping   # 应返回 PONG

# 本地
redis-cli ping    # 应返回 PONG
netstat -ano | findstr 6379
```

**配置检查**：`application.yml` → `spring.data.redis.host/port/password`

---

### Q2：JWT 密钥长度不足导致启动失败

**症状**：`IllegalStateException: jwt.secret must be at least 32 bytes (256 bits)`

**原因**：HS256 要求密钥 ≥ 256 bit（32 字节），HS384 要求 ≥ 384 bit（48 字节）

**解决**：
```yaml
# ✅ 正确（64 字符 = 512 bit）
jwt:
  secret: "a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2c3d4e5f6a1b2"

# ❌ 错误（20 字符）
jwt:
  secret: "tooshort1234567890"
```

生产环境请用环境变量注入：`JWT_SECRET=...`

---

### Q3：端口冲突

**症状**：`Port 8080 is already in use`

**解决**：
```bash
# 查找占用进程
netstat -ano | findstr 8080
taskkill /PID {pid} /F
# 或
netstat -ano | grep 8080 | awk '{print $5}' | xargs kill -9
```

---

### Q4：限流不生效

**排查清单**：
1. `application.yml` → `ratelimit.enabled = true`
2. Redis 连接正常（Q1 排查）
3. Redis 中能看到桶 key：`redis-cli keys "rl:*"`
4. 确认没有跳过 Auth 白名单（白名单路径 userId="anon"，仍会被 IP/path 维度限流）

---

### Q5：容器间 MySQL 连不上

**症状**：Gateway 容器内 `Communications link failure`

**排查**：
```bash
# 查看 gateway 容器日志
docker compose logs gateway

# 检查 mysql 容器是否已 ready
docker compose logs mysql | tail -20
# 应看到: "ready for connections"

# 手动从 gateway 容器内测试
docker compose exec gateway mysql -h mysql -u root -proot -e "SELECT 1"
```

---

### Q6：403 明明登录了还是权限不够

**排查**：
1. 登录返回的 roles 是否正确（看 login 响应 JSON 中 roles 数组）
2. 路由 metadata `required-roles` 是否与用户角色匹配（大小写敏感）
3. 用 `localhost:8080/actuator/health` 检查 Gateway 状态

---

## 生产环境加固建议

1. **密钥注入**：`JWT_SECRET` / `SIGN_APP_SECRET` / `MYSQL_PASSWORD` / `REDIS_PASSWORD` 全部用环境变量或 secrets 管理器
2. **TLS**：生产层前端 HTTPS → Gateway 也建议 HTTPS（Spring Boot `server.ssl.*`）
3. **网络隔离**：MySQL / Redis 只暴露到 Docker 内部网络，对宿主机关闭端口
4. **日志脱敏**：当前 logback pattern 已不打印 Token / 密码 / 签名，请勿改动
5. **限流调优**：根据业务实际 QPS 调整 `per-user/per-ip/per-path` 容量和速率
