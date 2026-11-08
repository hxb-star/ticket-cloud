#!/usr/bin/env bash
# 停止 7 个微服务容器，保留中间件和数据卷。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/docker"

# 必须显式列出服务：`docker compose stop` 不带服务名会停掉项目内所有服务，
# 包括没有 profile 的中间件，与「保留中间件」的意图相反。
docker compose --profile app stop \
  ticket-gateway \
  ticket-user-service \
  ticket-movie-service \
  ticket-seat-service \
  ticket-order-service \
  ticket-payment-service \
  ticket-notification-service

echo "微服务容器已停止（中间件仍在运行）"
