#!/usr/bin/env bash
# 构建 7 个微服务镜像。
# 前置：JDK 17、Maven 3.9、Docker Desktop 已启动。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# 与 compose 共用同一份 tag；docker/.env 不会自动进入 bash
if [ -f docker/.env ]; then
  set -a
  # shellcheck disable=SC1091
  . ./docker/.env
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

echo "== 宿主打包 =="
"$ROOT/scripts/build.sh" --skip-tests

for svc in "${SERVICES[@]}"; do
  jar="$ROOT/$svc/target/${svc}-1.0.0-SNAPSHOT.jar"
  [ -f "$jar" ] || { echo "缺少 $jar"; exit 1; }
  echo "== 构建镜像 ticket-cloud/${svc}:${TAG} =="
  docker build -f docker/service.Dockerfile \
    -t "ticket-cloud/${svc}:${TAG}" "$ROOT/$svc"
done

echo "全部镜像构建完成"
