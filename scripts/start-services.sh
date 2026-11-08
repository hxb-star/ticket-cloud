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

host_resolvable() {
  local host="$1"
  # 优先查 hosts 文件：Windows 下 .NET 的 DNS 查询不一定认 hosts 别名。
  # ^[^#]* 排除整行注释，避免把 "# 127.0.0.1 rocketmq" 误判为已配置。
  if grep -qiE "^[^#]*[[:space:]]${host}([[:space:]]|$)" \
    /c/Windows/System32/drivers/etc/hosts 2>/dev/null; then
    return 0
  fi
  if grep -qiE "^[^#]*[[:space:]]${host}([[:space:]]|$)" /etc/hosts 2>/dev/null; then
    return 0
  fi
  # 本机 Git Bash 没有 getent，非 Windows 环境通常有。
  if command -v getent >/dev/null 2>&1; then
    getent hosts "$host" >/dev/null 2>&1 && return 0
  fi
  # 最后用 ping。注意 Linux 的 -w 是秒（1000 会挂很久），必须按平台选参数。
  if command -v ping >/dev/null 2>&1; then
    case "$(uname -s 2>/dev/null || true)" in
      MINGW* | MSYS* | CYGWIN*)
        ping -n 1 -w 1000 "$host" >/dev/null 2>&1 && return 0
        ;;
      *)
        ping -c 1 -W 1 "$host" >/dev/null 2>&1 && return 0
        ;;
    esac
  fi
  return 1
}

# 宿主模式的 order-service 通过 RocketMQ proxy 广告的 rocketmq:18081 连接；
# 宿主机解析不了这个名字时客户端会启动失败。容器模式不需要此别名。
if ! host_resolvable rocketmq; then
  cat <<'EOF'
宿主模式的 order-service 需要解析 RocketMQ 的广告地址 rocketmq。
请用管理员权限在 C:\Windows\System32\drivers\etc\hosts 添加一行：
    127.0.0.1 rocketmq
（容器模式不需要这一步，直接使用 scripts/docker-up.sh）
EOF
  exit 1
fi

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
