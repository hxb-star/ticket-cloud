#!/usr/bin/env bash
# 停止所有中间件容器。保留容器和数据卷，下次 start-infra.sh 会原样恢复。
# 要清空数据请用 scripts/reset-data.sh（破坏性，带二次确认）。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/docker"

docker compose --profile observability stop
echo "中间件已停止（数据保留）"
