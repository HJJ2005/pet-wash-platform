#!/bin/bash
# ============================================================
# 停止全部服务（Git Bash 下运行）
#
#   bash stop-all.sh          # 全部停（含中间件，Docker 容器不动）
#   bash stop-all.sh biz      # 只停业务服务，保留 Nacos/Seata/XXL-JOB
#   bash stop-all.sh infra    # 只停中间件
#
# 顺序：先业务后中间件。反过来的话，业务服务会因为连不上 Nacos
# 而刷一堆 ERROR 日志（虽然不影响停止，但日志会很脏）。
# ============================================================
set -u

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT" || exit 1

MODE="${1:-all}"
PID_DIR="$ROOT/.pids"

# 通过端口找 PID —— 比读 .pid 文件可靠：
# 手敲 java -jar 起来的进程没有 pid 文件，但端口一定在
pid_of_port() {
    netstat -ano 2>/dev/null | grep LISTENING | grep ":$1 " | head -1 | awk '{print $NF}'
}

stop_port() {
    local port=$1 name=$2
    local pid
    pid=$(pid_of_port "$port")
    if [ -z "$pid" ]; then
        echo "  [--]   $name 未运行（:$port）"
        return 0
    fi
    taskkill //F //PID "$pid" > /dev/null 2>&1
    echo "  [STOP] $name（:$port, PID $pid）"
}

stop_biz() {
    echo "== 停业务服务 =="
    # 网关先停，避免它继续转发到正在关闭的下游
    stop_port 8080 "pet-gateway"
    stop_port 8089 "pet-seckill"
    stop_port 8086 "pet-notification"
    stop_port 8084 "pet-order"
    stop_port 8085 "pet-inventory"
    stop_port 8082 "pet-catalog"
    stop_port 8081 "pet-user"
    # 8087 report 目前是空壳，没在跑也照常提示
    stop_port 8087 "pet-report"
}

stop_infra() {
    echo "== 停中间件 =="
    stop_port 8088 "XXL-JOB admin"
    stop_port 8091 "Seata"
    stop_port 8848 "Nacos"
    echo "  [注意] RocketMQ 跑在 Docker 里，本脚本不动它"
}

case "$MODE" in
    biz)   stop_biz ;;
    infra) stop_infra ;;
    all)   stop_biz; stop_infra ;;
    *)     echo "用法: bash stop-all.sh [all|biz|infra]"; exit 1 ;;
esac

# 清理 PID 文件
if [ "$MODE" = "all" ] && [ -d "$PID_DIR" ]; then
    rm -f "$PID_DIR"/*.pid
fi

echo ""
echo "完成。"
