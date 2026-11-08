#!/usr/bin/env bash
# 启动中间件。
# 用法：
#   scripts/start-infra.sh                       只启动核心中间件（9 个容器）
#   scripts/start-infra.sh --with-observability  再加上可观测栈（共 19 个容器）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/docker"

# 脚本自己也要用 .env 里的 RocketMQ topic / 消费组变量
if [ -f .env ]; then
  set -a
  # shellcheck disable=SC1091
  . ./.env
  set +a
fi

WITH_OBS=0
[ "${1:-}" = "--with-observability" ] && WITH_OBS=1

if [ "$WITH_OBS" -eq 1 ]; then
  echo "== 启动核心中间件 + 可观测栈 =="
  docker compose --profile observability up -d
else
  echo "== 启动核心中间件 =="
  docker compose up -d
fi

echo "== 等待 MySQL / Redis 健康 =="
MYSQL=starting
REDIS=starting
for _ in $(seq 1 60); do
  MYSQL=$(docker inspect -f '{{.State.Health.Status}}' tc-mysql 2>/dev/null || echo starting)
  REDIS=$(docker inspect -f '{{.State.Health.Status}}' tc-redis 2>/dev/null || echo starting)
  [ "$MYSQL" = "healthy" ] && [ "$REDIS" = "healthy" ] && break
  sleep 2
done
echo "  MySQL=$MYSQL Redis=$REDIS"
[ "$MYSQL" = "healthy" ] || { echo "MySQL 未能就绪"; exit 1; }
[ "$REDIS" = "healthy" ] || { echo "Redis 未能就绪"; exit 1; }

echo "== 等待 RocketMQ 就绪（首次启动约 20-40 秒） =="
RMQ=starting
for _ in $(seq 1 90); do
  RMQ=$(docker inspect -f '{{.State.Health.Status}}' tc-rocketmq 2>/dev/null || echo starting)
  [ "$RMQ" = "healthy" ] && break
  sleep 2
done
echo "  RocketMQ=$RMQ"
[ "$RMQ" = "healthy" ] || { echo "RocketMQ 未能就绪"; exit 1; }

TOPIC="${ROCKETMQ_TOPIC:-ticket-order-timeout}"
GROUP="${ROCKETMQ_CONSUMER_GROUP:-ticket-order-timeout-consumer}"
RETRY="${ROCKETMQ_RETRY_MAX_TIMES:-3}"

# DELAY topic 必须显式创建：broker 的 autoCreateTopicEnable=false，
# 自动建出来的是 NORMAL，带 deliveryTimestamp 的消息会被拒绝。
# updateTopic 对已存在的 topic 是更新操作，可重复执行。
echo "== 创建/更新 DELAY topic: $TOPIC =="
TOPIC_OK=0
for _ in $(seq 1 30); do
  if MSYS_NO_PATHCONV=1 docker exec tc-rocketmq sh /home/rocketmq/rocketmq-5.3.2/bin/mqadmin updateTopic \
       -n rocketmq-namesrv:9876 -c DefaultCluster \
       -t "$TOPIC" -r 3 -w 3 \
       -a +message.type=DELAY >/dev/null 2>&1; then
    TOPIC_OK=1
    break
  fi
  sleep 2
done
if [ "$TOPIC_OK" -eq 1 ]; then
  echo "  topic 已就绪（message.type=DELAY）"
else
  echo "  ✗ topic $TOPIC 创建失败"
  exit 1
fi

# 5.x PushConsumerBuilder 没有 maxAttempts，重试策略在 Broker 的消费组配置里。
# 默认 16 次会拖很久才进 DLQ，本地显式设小。失败不阻断启动。
echo "== 设置消费组重试次数: $GROUP retryMaxTimes=$RETRY =="
if ! MSYS_NO_PATHCONV=1 docker exec tc-rocketmq sh /home/rocketmq/rocketmq-5.3.2/bin/mqadmin updateSubGroup \
      -n rocketmq-namesrv:9876 -c DefaultCluster \
      -g "$GROUP" -r "$RETRY" >/dev/null 2>&1; then
  echo "  ⚠ 消费组重试次数设置失败，将使用 Broker 默认值"
fi

if [ "$WITH_OBS" -eq 1 ]; then
  echo "== 等待 Elasticsearch 健康（首次启动约 30-60 秒） =="
  ES=starting
  for _ in $(seq 1 90); do
    ES=$(docker inspect -f '{{.State.Health.Status}}' tc-elasticsearch 2>/dev/null || echo starting)
    [ "$ES" = "healthy" ] && break
    sleep 2
  done
  echo "  Elasticsearch=$ES"
  [ "$ES" = "healthy" ] || { echo "Elasticsearch 未能就绪"; exit 1; }
fi

echo
echo "中间件就绪"
docker ps --format '  {{.Names}}  {{.Status}}' | sort
