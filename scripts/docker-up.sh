#!/usr/bin/env bash
# 启动中间件 + 7 个微服务，并等待全部健康。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/docker"

if [ -f .env ]; then
  set -a
  # shellcheck disable=SC1091
  . ./.env
  set +a
fi
TAG="${TICKET_IMAGE_TAG:-1.0.0-SNAPSHOT}"

SERVICES=(
  ticket-gateway
  ticket-user-service
  ticket-movie-service
  ticket-seat-service
  ticket-order-service
  ticket-payment-service
  ticket-notification-service
)

echo "== 检查镜像 =="
for svc in "${SERVICES[@]}"; do
  image="ticket-cloud/${svc}:${TAG}"
  docker image inspect "$image" >/dev/null 2>&1 || {
    echo "缺少镜像 $image"
    echo "请先执行 scripts/build-images.sh"
    exit 1
  }
done

echo "== 启动中间件 =="
docker compose up -d

echo "== 等待 Nacos 8848 / 9848 =="
NACOS_OK=0
for _ in $(seq 1 60); do
  if (exec 3<>/dev/tcp/127.0.0.1/8848) 2>/dev/null \
     && (exec 3<>/dev/tcp/127.0.0.1/9848) 2>/dev/null; then
    NACOS_OK=1
    break
  fi
  sleep 2
done
[ "$NACOS_OK" -eq 1 ] || { echo "Nacos 未就绪"; exit 1; }
echo "  Nacos OK"

echo "== 启动微服务 =="
docker compose --profile app up -d

echo "== 等待容器健康（最多 120 秒/服务） =="
for svc in "${SERVICES[@]}"; do
  cname="tc-${svc#ticket-}"
  OK=0
  STATUS=missing
  for _ in $(seq 1 60); do
    STATUS=$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$cname" 2>/dev/null || echo missing)
    if [ "$STATUS" = "healthy" ]; then
      OK=1
      break
    fi
    if [ "$STATUS" = "unhealthy" ] || [ "$STATUS" = "exited" ]; then
      break
    fi
    sleep 2
  done

  if [ "$OK" -eq 1 ]; then
    echo "  $cname OK"
  else
    echo "  $cname 启动失败（$STATUS），日志末尾："
    docker logs --tail 50 "$cname" 2>&1 || true
    exit 1
  fi
done

echo "全部服务已启动"
