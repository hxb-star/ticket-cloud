#!/usr/bin/env bash
# 启动 7 个微服务并等待健康检查通过。
# 顺序：user -> movie -> seat -> order -> payment -> notification -> gateway
# 日志：/tmp/tc/<service>.log（控制台输出）；JSON 日志仍由 logback 写到 logs/*.json
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
mkdir -p /tmp/tc

SERVICES=(
  "ticket-user-service:8081"
  "ticket-movie-service:8082"
  "ticket-seat-service:8083"
  "ticket-order-service:8085"
  "ticket-payment-service:8086"
  "ticket-notification-service:8087"
  "ticket-gateway:8080"
)

port_busy() {
  # 优先用 TCP 连接探测：本机部分 Windows 版本的 netstat 会漏报监听 socket
  # （状态报成 0 或 ESTABLISHED），按 "netstat ... LISTENING" 判断会误判为端口空闲。
  if (exec 3<>"/dev/tcp/127.0.0.1/$1") 2>/dev/null; then
    return 0
  fi
  # 不支持 /dev/tcp 的环境（如 macOS 自带 bash）退回 netstat。
  command -v netstat >/dev/null 2>&1 &&
    netstat -ano 2>/dev/null | grep LISTENING | grep -q ":$1 "
}

for entry in "${SERVICES[@]}"; do
  name="${entry%%:*}"
  port="${entry##*:}"
  jar="$ROOT/$name/target/$name-1.0.0-SNAPSHOT.jar"

  if [ ! -f "$jar" ]; then
    echo "缺少 $jar"
    echo "请先执行 scripts/build.sh"
    exit 1
  fi

  if port_busy "$port"; then
    echo "$name 已在 $port 运行，跳过"
    continue
  fi

  echo "启动 $name (:$port)"
  nohup java -jar "$jar" > "/tmp/tc/$name.log" 2>&1 &
done

echo "== 等待健康检查（最多 120 秒/服务） =="
for entry in "${SERVICES[@]}"; do
  name="${entry%%:*}"
  port="${entry##*:}"
  OK=0
  for _ in $(seq 1 60); do
    if curl -fsS "http://127.0.0.1:$port/actuator/health" >/dev/null 2>&1; then
      OK=1
      break
    fi
    sleep 2
  done

  if [ "$OK" -eq 1 ]; then
    echo "  $name:$port OK"
  else
    echo "  $name:$port 启动失败，日志末尾："
    tail -30 "/tmp/tc/$name.log" 2>/dev/null || true
    exit 1
  fi
done

echo "全部服务已启动"
