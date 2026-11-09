-- ============================================================
-- 令牌桶限流 Lua 脚本（Spring Cloud Gateway 专用）
-- ============================================================
-- 原子操作：初始化桶 → 补充 token → 消费 token → 计算 retryAfter
-- 防止"先查后写"在并发下被击穿。
--
-- KEYS[1] = bucketKey     (桶在 Redis 中的存储 key)
-- ARGV[1] = capacity      (桶容量：最大 token 数)
-- ARGV[2] = refillRate    (每秒补充 token 数)
-- ARGV[3] = nowMillis     (当前时间戳，毫秒)
--
-- 返回：{ allowed, retryAfterSeconds }
--   allowed=1 表示放行，allowed=0 表示被限流
--   retryAfterSeconds 为 0 或估算的重试秒数
-- ============================================================

local bucketKey = KEYS[1]
local capacity  = tonumber(ARGV[1])
local refillRate = tonumber(ARGV[2])
local nowMillis = tonumber(ARGV[3])

-- === 1. 读取 / 初始化桶 ===
local exists = redis.call('EXISTS', bucketKey)
local tokens
local lastRefill

if exists == 0 then
    -- 首次访问：满桶起步
    tokens = capacity
    lastRefill = nowMillis
    redis.call('HSET', bucketKey, 'tokens', tokens, 'lastRefill', lastRefill)
else
    local vals = redis.call('HMGET', bucketKey, 'tokens', 'lastRefill')
    tokens     = tonumber(vals[1])
    lastRefill = tonumber(vals[2])
    if tokens == nil then
        tokens = capacity
        lastRefill = nowMillis
    end
end

-- === 2. 按时间差补充 token（令牌注入） ===
local elapsedSec = (nowMillis - lastRefill) / 1000.0
if elapsedSec > 0 then
    local newTokens = tokens + elapsedSec * refillRate
    if newTokens > capacity then
        newTokens = capacity
    end
    tokens = newTokens
    lastRefill = nowMillis
end

-- === 3. 消费一个 token ===
if tokens >= 1 then
    tokens = tokens - 1
    redis.call('HSET', bucketKey, 'tokens', tokens, 'lastRefill', lastRefill)
    -- 设 TTL：桶自然空的时间 + 60s 冗余，避免僵尸 key
    local ttlSec = math.ceil(capacity / refillRate) + 60
    redis.call('EXPIRE', bucketKey, ttlSec)
    return { 1, 0 }
else
    -- === 4. 被限流：返回估算重试秒数 ===
    local missing = 1 - tokens
    local retryAfter = math.ceil(missing / refillRate)
    redis.call('HSET', bucketKey, 'tokens', 0, 'lastRefill', lastRefill)
    local ttlSec = math.ceil(capacity / refillRate) + 60
    redis.call('EXPIRE', bucketKey, ttlSec)
    return { 0, retryAfter }
end
