#!/usr/bin/env bash
# ============================================================================
# api-gateway-auth 一键启动脚本
# ============================================================================
# 功能：
#   1. 检查 Docker 是否可用
#   2. 构建 Maven 包（跳过测试）
#   3. docker compose build + up -d
#   4. 等待 gateway 健康检查通过
#   5. 提示登录命令
# ============================================================================

set -euo pipefail

GREEN="\033[32m"
YELLOW="\033[33m"
RED="\033[31m"
NC="\033[0m"

info()  { echo -e "${GREEN}[INFO]${NC} $*"; }
warn()  { echo -e "${YELLOW}[WARN]${NC} $*"; }
error() { echo -e "${RED}[ERROR]${NC} $*"; exit 1; }

# ---- 0. 检查依赖 ----
command -v docker >/dev/null 2>&1 || error "未安装 Docker，请先安装 Docker Desktop / Docker Engine"
docker compose version >/dev/null 2>&1 || error "未安装 Docker Compose v2"

# ---- 1. Maven 构建 ----
if [ ! -f target/api-gateway-auth.jar ]; then
    info "首次构建，执行 mvn clean package -DskipTests ..."
    mvn clean package -DskipTests -B -q || error "Maven 构建失败"
fi

# ---- 2. 启动 ----
info "docker compose up -d --build"
docker compose up -d --build

# ---- 3. 等待健康检查 ----
info "等待 Gateway 健康检查（最多 90s）..."
MAX_WAIT=90
elapsed=0
while [ $elapsed -lt $MAX_WAIT ]; do
    if curl -sf http://localhost:8080/actuator/health >/dev/null 2>&1; then
        info "✅ Gateway 已就绪"
        break
    fi
    sleep 3
    elapsed=$((elapsed + 3))
    printf "\r  等待中... %ds" $elapsed
done
echo

if [ $elapsed -ge $MAX_WAIT ]; then
    error "Gateway 未能在 $MAX_WAIT s 内就绪。运行 'docker compose logs -f gateway' 查看原因"
fi

# ---- 4. 打印快速上手 ----
cat <<EOF
${GREEN}==========================================
  api-gateway-auth 启动成功！
==========================================${NC}

快速上手：

  # 登录（演示账号）
  curl -s -X POST http://localhost:8080/auth/login \\
    -H "Content-Type: application/json" \\
    -d '{"username":"admin","password":"admin123"}'

  # 拿 Token 访问受保护接口
  TOKEN=\$(curl -s -X POST http://localhost:8080/auth/login \\
    -H "Content-Type: application/json" \\
    -d '{"username":"admin","password":"admin123"}' | grep -o '"accessToken":"[^"]*"' | cut -d'"' -f4)
  curl -s -H "Authorization: Bearer \$TOKEN" http://localhost:8080/api/order

  # 登出（同 Token 立即失效）
  curl -s -X POST -H "Authorization: Bearer \$TOKEN" http://localhost:8080/auth/logout

运维命令：
  docker compose logs -f gateway   # 看日志
  docker compose ps                 # 看状态
  docker compose down -v            # 停掉并清数据
EOF
