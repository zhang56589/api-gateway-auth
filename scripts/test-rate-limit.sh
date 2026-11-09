#!/usr/bin/env bash
# ============================================================================
# 限流压测验证脚本
# ============================================================================
# 用法：
#   bash scripts/test-rate-limit.sh
#
# 说明：
#   默认演示路由 order-service 的限流配置是 per-user=50/5s，
#   快速打 60 次请求，预期部分返回 429 并携带 Retry-After 头。
# ============================================================================

set -euo pipefail

GREEN="\033[32m"
YELLOW="\033[33m"
RED="\033[31m"
NC="\033[0m"

BASE="http://localhost:8080"
TOKEN=""
TARGET_PATH="/api/order"
TOTAL=60
PASS=0
BLOCK=0

# ---- 1. 登录拿 Token ----
echo "=== Step 1: 登录获取 Token ==="
LOGIN_RESP=$(curl -s -X POST "$BASE/auth/login" \
    -H "Content-Type: application/json" \
    -d '{"username":"admin","password":"admin123"}')

TOKEN=$(echo "$LOGIN_RESP" | grep -o '"accessToken":"[^"]*"' | cut -d'"' -f4)

if [ -z "$TOKEN" ]; then
    echo -e "${RED}❌ 登录失败，原始响应：${NC}"
    echo "$LOGIN_RESP"
    exit 1
fi
echo -e "${GREEN}✅ 登录成功，拿到 Token${NC}"

# ---- 2. 压测 ----
echo ""
echo "=== Step 2: 快速并发请求 ${TOTAL} 次 ${TARGET_PATH} ==="

for i in $(seq 1 $TOTAL); do
    CODE=$(curl -s -o /dev/null -w "%{http_code}" \
        -X POST "$BASE$TARGET_PATH" \
        -H "Authorization: Bearer $TOKEN" \
        -H "Content-Type: application/json" \
        -d "{\"i\":$i}")

    if [ "$CODE" = "200" ] || [ "$CODE" = "404" ]; then
        PASS=$((PASS + 1))
        printf "  [%02d] %s  " $i "${GREEN}PASS${NC}"
    elif [ "$CODE" = "429" ]; then
        BLOCK=$((BLOCK + 1))
        printf "  [%02d] %s  " $i "${RED}429 BLOCKED${NC}"
    elif [ "$CODE" = "401" ]; then
        echo -e "  [%02d] ${YELLOW}401 UNAUTHORIZED${NC} (Token 可能已过期)" $i
    else
        echo -e "  [%02d] ${YELLOW}HTTP $CODE${NC}" $i
    fi

    if [ $((i % 10)) -eq 0 ]; then
        echo ""
    fi
done

# ---- 3. 汇总 ----
echo ""
echo "=== Step 3: 汇总 ==="
echo "  放行 (200):  $PASS"
echo "  限流 (429):  $BLOCK"
echo "  总计:        $TOTAL"

if [ $BLOCK -gt 0 ]; then
    echo -e "${GREEN}✅ 限流生效！有 $BLOCK 次被 Redis 令牌桶拦截，返回 429。${NC}"

    # 验证 Retry-After 头
    echo ""
    echo "=== Step 4: 验证 Retry-After 响应头 ==="
    HEADERS=$(curl -s -I -X POST "$BASE$TARGET_PATH" \
        -H "Authorization: Bearer $TOKEN" \
        -H "Content-Type: application/json" \
        -d '{}')
    RETRY=$(echo "$HEADERS" | grep -i "^retry-after:" | awk '{print $2}' | tr -d '\r')
    if [ -n "$RETRY" ]; then
        echo -e "  ${GREEN}✅ Retry-After: ${RETRY}s${NC}"
    else
        echo -e "  ${YELLOW}⚠  本次未触发限流，Retry-After 头缺失（可能请求量不足）${NC}"
    fi
else
    echo -e "${YELLOW}⚠  未触发限流。可能原因：${NC}"
    echo "  1. 本配置 per-user.capacity=50, 你这次 ${TOTAL} 次请求还没打满"
    echo "  2. 改大 TOTAL 或等待 1s 让令牌桶自动补充再测"
    echo "  3. 检查 Gateway 日志: docker compose logs gateway"
fi

# ---- 4. 压完后等 1s 再测恢复 ----
echo ""
echo "=== Step 5: 令牌补充验证（等 2s 让令牌桶恢复）==="
sleep 2
CODE=$(curl -s -o /dev/null -w "%{http_code}" \
    -X POST "$BASE$TARGET_PATH" \
    -H "Authorization: Bearer $TOKEN" \
    -H "Content-Type: application/json" \
    -d '{"recover":1}')
if [ "$CODE" = "200" ] || [ "$CODE" = "404" ]; then
    echo -e "  ${GREEN}✅ 2s 后请求通过 —— 令牌桶已自动补充${NC}"
else
    echo -e "  ${YELLOW}⚠  仍然 $CODE —— 桶可能还在冷却期${NC}"
fi
