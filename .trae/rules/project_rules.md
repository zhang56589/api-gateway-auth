# api-gateway-auth 项目规则

> 本文件约束所有后续代码生成行为，任何修改必须先过此规则。

---

## 一、技术栈约束

- **语言与版本**：Java 17，Spring Boot 3.2.x，Spring Cloud 2023.0.x
- **禁止引入 Spring Security 全家桶**，仅允许 `spring-security-crypto`（BCrypt 密码哈希）
- **构建工具**：Maven 单模块，禁止拆多模块

---

## 二、代码风格

| 项 | 规范 |
|---|---|
| 包名 | `com.example.gateway.{filter,auth,rbac,ratelimit,sign,config,common}` |
| 类名 | 大驼峰（PascalCase） |
| 常量 | 全大写下划线（`MAX_RETRY_COUNT`） |
| 变量/方法 | 小驼峰（camelCase） |
| 注入方式 | **统一构造器注入**，禁止字段 `@Autowired` |
| 魔法值 | 禁止出现，必须提取为类常量或配置属性 |
| 空指针 | 所有外部入参做非空/合法性校验 |

---

## 三、分层约束

```
com.example.gateway
├── filter/        ← 只做过滤链编排，业务下沉到其他包
├── auth/          ← JWT 签发、校验、黑名单、认证 Controller
├── rbac/          ← 角色常量 + 权限校验
├── ratelimit/     ← 令牌桶限流（Lua 原子实现）
├── sign/          ← HMAC-SHA256 请求签名校验
├── config/        ← 仅放配置类（@Configuration / @ConfigurationProperties）
└── common/        ← 通用：ApiResponse、GatewayException、GlobalErrorHandler、TraceIdHolder
```

- **filter 层**：只处理请求头、调用下层服务、写响应；不写业务逻辑
- **config 层**：禁止出现 `@Service` / `@Component` 业务 Bean

---

## 四、异常规范

- 业务异常统一抛 `GatewayException`，由 `GlobalErrorHandler` 转 `ApiResponse`
- 错误码：401 认证失败 / 403 授权失败 / 429 限流 / 500 内部错误
- **禁止吞异常**：`catch` 块必须处理或重新抛出

---

## 五、安全约束

1. **JWT 密钥**：必须从配置读，长度 ≥ 32 字节（256 bit）；生产环境用环境变量注入
2. **日志红线**：禁止打印 Token 明文、密码、签名原文、完整 Authorization 头
3. **黑名单 TTL**：Token 失效后 jti 写 Redis 必须带 TTL（= Token 剩余有效期），禁止永久存储
4. **敏感头过滤**：`X-User-Id`、`X-Internal-*`、`X-Trace-Id`（客户端伪造）必须移除

---

## 六、限流约束

- Lua 脚本必须原子执行，禁止拆成多步 Redis 操作
- 限流 key 格式：`ratelimit:{维度}:{值}`，带业务前缀
- 超限响应必须带 `Retry-After` 头（单位秒）

---

## 七、测试要求

| 类 | 测试方式 |
|---|---|
| JwtService | Mock 时钟 + 纯 JWT 编解码 |
| TokenBlacklist | 真实 Redis（Testcontainers）|
| RateLimiter | **禁止 Mock Lua 执行**，必须 Testcontainers 真实 Redis |
| SignVerifier | Mock 时钟 + 固定密钥验签 |

- 单测覆盖率 ≥ 80%（核心类）
- 每个测试方法名：`方法名_场景_预期结果`

---

## 八、文档要求

- README.md 每次功能变更同步更新
- CHANGELOG.md 遵循 Keep a Changelog + 语义化版本
- 新增接口必须更新 `docs/api.md`
- 部署变更必须更新 `docs/deploy.md`

---

## 九、Git 规范

Conventional Commits：

```
feat:     新功能
fix:      Bug 修复
docs:     文档变更
style:    代码格式（不影响逻辑）
refactor: 重构
test:     测试补充
chore:    构建/工具变更
security: 安全加固
```

---

## 十、禁止事项

- ❌ 拆多模块
- ❌ 方法级注解鉴权（网关拿不到 Spring Security 上下文）
- ❌ 引入 Nacos / Consul / Eureka 注册中心
- ❌ 引入 Apollo / Nacos Config 配置中心
- ❌ 硬编码密钥、密码、签名
- ❌ 日志打印敏感信息
