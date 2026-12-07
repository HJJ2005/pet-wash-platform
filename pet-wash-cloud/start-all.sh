#!/bin/bash
# ============================================================
# 一键启动全部服务（Git Bash 下运行）
#
#   bash start-all.sh          # 全部启动（中间件 + 业务）
#   bash start-all.sh infra    # 只启动 Nacos / Seata / XXL-JOB
#   bash start-all.sh biz      # 只启动业务服务（前提：infra 已就绪）
#
# 启动顺序是有依赖的，不能并行：
#   Nacos  → 所有服务都要注册和拉配置
#   Seata  → order 的 @GlobalTransactional 要连 TC
#   MQ     → order / notification / seckill 的 Producer 初始化时会连 NameServer
#
# 日志：logs/<服务名>.log      PID：.pids/<服务名>.pid
# ============================================================
set -u

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT" || exit 1

MODE="${1:-all}"

LOG_DIR="$ROOT/logs"
PID_DIR="$ROOT/.pids"
mkdir -p "$LOG_DIR" "$PID_DIR"

# ---- JDK 17 强封装放行 -------------------------------------------
# Seata 的 undo_log 序列化、RocketMQ 的 Netty DirectByteBuffer 都靠反射访问
# JDK 内部类，JDK 17 起默认禁止。缺这些参数会抛 InaccessibleObjectException。
JVM_OPENS="--add-opens java.base/java.lang=ALL-UNNAMED \
--add-opens java.base/java.lang.reflect=ALL-UNNAMED \
--add-opens java.base/java.util=ALL-UNNAMED \
--add-opens java.base/java.nio=ALL-UNNAMED \
--add-opens java.base/sun.nio.ch=ALL-UNNAMED"

# ---- 各组件路径（改机器时只改这里）------------------------------
NACOS_HOME="D:/soft/nacos"
SEATA_HOME="D:/soft/seata/seata"
XXL_HOME="D:/soft/xxl-job/xxl-job-2.4.0/xxl-job-admin"
DOCKER="C:/Users/hjj70/AppData/Local/Programs/DockerDesktop/resources/bin/docker.exe"

# ---- 工具函数 ---------------------------------------------------
is_port_up() {
    netstat -ano 2>/dev/null | grep LISTENING | grep -q ":$1 "
}

# 等待端口就绪，最多等 $3 秒
wait_port() {
    local port=$1 name=$2 timeout=${3:-90}
    local i=0
    while [ $i -lt "$timeout" ]; do
        if is_port_up "$port"; then
            echo "  [OK]   $name  :$port"
            return 0
        fi
        sleep 2
        i=$((i + 2))
    done
    echo "  [FAIL] $name  :$port 超时未就绪 —— 看 logs/$name.log"
    return 1
}

# 启动一个 java -jar 服务
start_jar() {
    local name=$1 port=$2 jar=$3
    shift 3
    if is_port_up "$port"; then
        echo "  [SKIP] $name 已在运行（:$port）"
        return 0
    fi
    if [ ! -f "$jar" ]; then
        echo "  [MISS] $name 的 jar 不存在：$jar（先 mvn package）"
        return 1
    fi
    nohup java $JVM_OPENS -jar "$jar" --server.port="$port" "$@" > "$LOG_DIR/$name.log" 2>&1 &
    echo $! > "$PID_DIR/$name.pid"
    echo "  [..]   $name 启动中（PID $(cat "$PID_DIR/$name.pid")）"
}

# ---- 1. Docker / RocketMQ ---------------------------------------
start_docker() {
    echo "== Docker 容器 =="
    if ! "$DOCKER" info > /dev/null 2>&1; then
        echo "  [FAIL] Docker Desktop 没启动，请先从开始菜单打开它"
        return 1
    fi
    # 容器配了 restart: unless-stopped，但 Docker 刚起来时可能还在拉起中
    "$DOCKER" start rmqnamesrv rmqbroker > /dev/null 2>&1
    wait_port 9876 "rmqnamesrv" 60
}

# ---- 2. 中间件 --------------------------------------------------
start_infra() {
    echo "== 中间件 =="

    if is_port_up 8848; then
        echo "  [SKIP] Nacos 已在运行（:8848）"
    else
        ( cd "$NACOS_HOME" && nohup java -Dnacos.standalone=true \
            -Dnacos.home="$NACOS_HOME" -Dserver.port=8848 \
            -jar target/nacos-server.jar > "$LOG_DIR/nacos.log" 2>&1 &
          echo $! > "$PID_DIR/nacos.pid" )
        echo "  [..]   Nacos 启动中"
        wait_port 8848 "Nacos" 120 || return 1
    fi

    if is_port_up 8091; then
        echo "  [SKIP] Seata 已在运行（:8091）"
    else
        # 注意：Seata 用 jcommander 解析参数，只认 -p，不能传 --server.port
        # （传了会打印 help 直接退出）。控制台端口靠 -Dserver.port 固定，
        # 否则本机的 SERVER__PORT 环境变量会把 7091 顶成随机端口。
        nohup java -Dserver.port=7091 -server \
            -Dloader.path="$SEATA_HOME/lib" -Xmx768m -Xms768m \
            -Dspring.config.location="$SEATA_HOME/conf/application.yml" \
            -Dlogging.config="$SEATA_HOME/conf/logback-spring.xml" \
            -jar "$SEATA_HOME/target/seata-server.jar" -p 8091 \
            > "$LOG_DIR/seata.log" 2>&1 &
        echo $! > "$PID_DIR/seata.pid"
        echo "  [..]   Seata 启动中"
        wait_port 8091 "Seata" 90 || return 1
    fi

    if is_port_up 8088; then
        echo "  [SKIP] XXL-JOB admin 已在运行（:8088）"
    else
        nohup java -jar "$XXL_HOME/target/xxl-job-admin-2.4.0.jar" \
            --server.port=8088 \
            --spring.datasource.url="jdbc:mysql://127.0.0.1:3306/xxl_job?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai" \
            --spring.datasource.username=root \
            --spring.datasource.password=123456 \
            > "$LOG_DIR/xxl-job.log" 2>&1 &
        echo $! > "$PID_DIR/xxl-job.pid"
        echo "  [..]   XXL-JOB admin 启动中"
        wait_port 8088 "XXL-JOB" 90 || return 1
    fi
}

# ---- 3. 业务服务 ------------------------------------------------
start_biz() {
    echo "== 业务服务 =="

    if ! is_port_up 8848; then
        echo "  [FAIL] Nacos 没起来，业务服务会全部启动失败。先跑：bash start-all.sh infra"
        return 1
    fi

    # 不依赖 MQ 的先起，能更快看到端口
    start_jar pet-user         8081 pet-user/target/pet-user-1.0-SNAPSHOT.jar
    start_jar pet-catalog      8082 pet-catalog/target/pet-catalog-1.0-SNAPSHOT.jar
    start_jar pet-inventory    8085 pet-inventory/target/pet-inventory-1.0-SNAPSHOT.jar

    wait_port 8081 "pet-user" 90
    wait_port 8082 "pet-catalog" 90
    wait_port 8085 "pet-inventory" 90

    # 依赖 MQ 的后起
    start_jar pet-order        8084 pet-order/target/pet-order-1.0-SNAPSHOT.jar
    start_jar pet-notification 8086 pet-notification/target/pet-notification-1.0-SNAPSHOT.jar
    start_jar pet-seckill      8089 pet-seckill/target/pet-seckill-1.0-SNAPSHOT.jar

    wait_port 8084 "pet-order" 120
    wait_port 8086 "pet-notification" 120
    wait_port 8089 "pet-seckill" 120

    # 报表服务：只读订单聚合，不参与下单链路，放最后
    start_jar pet-report       8087 pet-report/target/pet-report-1.0-SNAPSHOT.jar
    wait_port 8087 "pet-report" 90

    # 网关最后起：它会去 Nacos 拉下游实例列表
    start_jar pet-gateway      8080 pet-gateway/target/pet-gateway-1.0-SNAPSHOT.jar
    wait_port 8080 "pet-gateway" 90
}

# ---- 主流程 -----------------------------------------------------
case "$MODE" in
    infra)
        start_infra
        ;;
    biz)
        start_biz
        ;;
    all)
        start_docker || echo "  （RocketMQ 不可用，order/notification/seckill 会启动失败）"
        start_infra
        start_biz
        ;;
    *)
        echo "用法: bash start-all.sh [all|infra|biz]"
        exit 1
        ;;
esac

echo ""
echo "启动结果："
for p in 8848 8091 8088 9876 8081 8082 8084 8085 8086 8089 8080; do
    if is_port_up "$p"; then echo "  :$p  UP"; else echo "  :$p  --"; fi
done
echo ""
echo "查看日志:  tail -f logs/<服务名>.log"
echo "停止全部:  bash stop-all.sh"
