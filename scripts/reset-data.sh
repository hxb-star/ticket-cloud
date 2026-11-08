#!/usr/bin/env bash
# ⚠ 破坏性脚本：删除全部数据卷和服务日志。
# 只有输入 YES 才会执行。执行后下次启动会重新跑 init-sql。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

cat <<'EOF'
⚠ 这会删除以下 Docker 卷中的全部数据：
    mysql-data / redis-data / nacos-data / kafka-data
    rocketmq-store / rocketmq-logs / rocketmq-namesrv-logs
    es-data / grafana-data
  以及项目根目录下的 logs/ 目录。
  不可恢复。
EOF

read -r -p "确认请输入 YES：" ANSWER
[ "$ANSWER" = "YES" ] || { echo "已取消"; exit 1; }

cd "$ROOT/docker"
docker compose --profile observability down -v
rm -rf "$ROOT/logs"

echo "数据已清空。下次启动会重新执行 init-sql 并重建队列/索引。"
