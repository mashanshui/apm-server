#!/bin/sh
# 在隔离网络验证 Web 先启动、上游地址变化时的自动恢复，不接触实际业务服务。
set -eu

# 每次测试独立命名，避免并发冲突。
network="apm-dns-test-$$"
# 使用待发布配置构建的 Web 镜像。
image=${1:-apm-server-web}
# 网关容器在两轮请求期间持续运行。
gateway="$network-web"

# 清理本次创建的容器与网络。
cleanup() {
    docker rm -f "$gateway" "$network-first" "$network-next" >/dev/null 2>&1 || true
    docker network rm "$network" >/dev/null
}

# 用双端口模拟后端和 MCP，回显实例及请求路径。
start_peer() {
    docker run -d --name "$network-$1" --network "$network" --network-alias backend --network-alias mcp \
        --entrypoint sh "$image" -ec '
        echo "server { listen 8080; listen 3010; return 200 \"$1:\$server_port:\$request_uri\"; }" > /etc/nginx/conf.d/default.conf
        exec nginx -g "daemon off;"' sh "$1" >/dev/null
}

# 在有限时间内检查代理目标、端口、路径和查询参数。
check_route() {
    # 剩余重试次数。
    remaining=15
    while [ "$remaining" -gt 0 ]; do
        # 仅从网关内部发起测试请求。
        result=$(docker exec "$gateway" wget -T 1 -qO- "http://127.0.0.1$1" || true)
        if [ "$result" = "$2" ]; then
            echo "代理验证通过 $result"
            return
        fi
        remaining=$((remaining - 1))
        sleep 1
    done
    echo "代理验证失败，期望 $2，实际 $result" >&2
    docker logs --tail 10 "$gateway" >&2
    exit 1
}

docker network create --internal "$network" >/dev/null
trap cleanup EXIT
docker run -d --network "$network" --name "$gateway" "$image" >/dev/null
sleep 2
start_peer first
check_route /healthz first:8080:/actuator/health
check_route /mcp first:3010:/mcp
# 先创建新实例占用不同地址，再移除旧实例。
start_peer next
docker rm -f "$network-first" >/dev/null
check_route '/api/v1/session?q=1' 'next:8080:/api/v1/session?q=1'
check_route /healthz next:8080:/actuator/health
check_route /mcp next:3010:/mcp
check_route /ingest/test next:8080:/ingest/test
check_route /api/test/symbols/native-batches next:8080:/api/test/symbols/native-batches
