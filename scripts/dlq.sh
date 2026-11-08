#!/usr/bin/env bash
# RocketMQ 死信队列工具。
# 用法：
#   scripts/dlq.sh check                检查 DLQ 是否为空（非空退出码 1）
#   scripts/dlq.sh list                 列出 DLQ topic / 消息量 / 消费进度
#   scripts/dlq.sh show <orderNo>       按订单号查看 DLQ 消息体
#   scripts/dlq.sh replay <orderNo>     重投到 ticket-order-timeout（需输入 YES）
#   scripts/dlq.sh replay <orderNo> --yes  跳过确认
#   scripts/dlq.sh export               导出全部 DLQ 消息（可重定向到文件）
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [ -f docker/.env ]; then
  set -a
  # shellcheck disable=SC1091
  . ./docker/.env
  set +a
fi

GROUP="${ROCKETMQ_CONSUMER_GROUP:-ticket-order-timeout-consumer}"
TOPIC="${ROCKETMQ_TOPIC:-ticket-order-timeout}"
DLQ="%DLQ%${GROUP}"
NS="rocketmq-namesrv:9876"
CONTAINER="tc-rocketmq"
MQADMIN="/home/rocketmq/rocketmq-5.3.2/bin/mqadmin"

mqadmin() {
  MSYS_NO_PATHCONV=1 docker exec "$CONTAINER" sh "$MQADMIN" "$@"
}

container_exec() {
  MSYS_NO_PATHCONV=1 docker exec "$CONTAINER" "$@"
}

die() { echo "✗ $*" >&2; exit 1; }

dlq_count() {
  local out
  out=$(mqadmin topicStatus -n "$NS" -t "$DLQ" 2>&1 || true)
  if echo "$out" | grep -qE "No topic route info|not exist|not matched|CODE:"; then
    echo 0
    return
  fi
  # 列：#Broker #QID #MinOffset #MaxOffset #LastUpdate
  echo "$out" | awk 'NF >= 4 && $2 ~ /^[0-9]+$/ { sum += $4 } END { print sum + 0 }'
}

cmd_check() {
  local count
  count=$(dlq_count)
  if [ "$count" -eq 0 ]; then
    echo "DLQ 为空: $DLQ"
    return 0
  fi
  echo "✗ DLQ 非空: $DLQ 共 $count 条消息"
  echo "  查看: scripts/dlq.sh list"
  echo "  定位: scripts/dlq.sh show <orderNo>"
  return 1
}

cmd_list() {
  echo "== DLQ topics =="
  mqadmin topicList -n "$NS" 2>/dev/null | grep -E '%DLQ%' || echo "  无 DLQ topic"

  echo
  echo "== $DLQ =="
  mqadmin topicStatus -n "$NS" -t "$DLQ" 2>&1 || true

  echo
  echo "== 消费组 $GROUP =="
  local progress
  if progress=$(mqadmin consumerProgress -n "$NS" -g "$GROUP" 2>&1); then
    echo "$progress" | tail -n 12
  elif echo "$progress" | grep -q "No topic route info.*%RETRY%"; then
    echo "  （尚未发生重试，%RETRY% topic 不存在；这是正常现象）"
  else
    echo "$progress" | tail -n 5
  fi
}

message_ids_by_key() {
  local order_no="$1"
  mqadmin queryMsgByKey -n "$NS" -t "$DLQ" -k "$order_no" 2>&1 \
    | awk 'NF >= 3 && $1 ~ /^[0-9A-Fa-f]+$/ && length($1) > 10 { print $1 }'
}

body_path_by_id() {
  local id="$1"
  mqadmin queryMsgByUniqueKey -n "$NS" -t "$DLQ" -i "$id" 2>&1 \
    | sed -n 's/^Message Body Path:[[:space:]]*//p' | head -1 | tr -d '\r'
}

cmd_show() {
  local order_no="${1:-}"
  [ -n "$order_no" ] || die "用法: scripts/dlq.sh show <orderNo>"

  local ids id path body
  ids=$(message_ids_by_key "$order_no")
  [ -n "$ids" ] || die "DLQ 中未找到 orderNo=$order_no"

  echo "orderNo=$order_no 命中 $(echo "$ids" | wc -l | tr -d ' ') 条消息"
  for id in $ids; do
    echo "--- $id ---"
    mqadmin queryMsgByUniqueKey -n "$NS" -t "$DLQ" -i "$id" 2>&1 \
      | grep -E "Message ID|Topic|Properties|Message Body Path" | head -4 || true
    path=$(body_path_by_id "$id")
    if [ -n "$path" ]; then
      body=$(container_exec cat "$path" 2>/dev/null | tr -d '\r' || true)
      [ -n "$body" ] && echo "BODY: $body"
    fi
  done
}

cmd_replay() {
  local order_no="${1:-}"
  local yes="${2:-}"
  [ -n "$order_no" ] || die "用法: scripts/dlq.sh replay <orderNo> [--yes]"

  local id path body
  id=$(message_ids_by_key "$order_no" | head -1)
  [ -n "$id" ] || die "DLQ 中未找到 orderNo=$order_no"

  path=$(body_path_by_id "$id")
  [ -n "$path" ] || die "无法读取消息体（messageId=$id）"
  body=$(container_exec cat "$path" | tr -d '\r')

  python -c 'import json,sys; d=json.loads(sys.argv[1]); assert d.get("orderNo")' "$body" >/dev/null 2>&1 \
    || die "消息体不是合法 JSON 或缺少 orderNo: $body"

  echo "将重投: orderNo=$order_no messageId=$id"
  echo "BODY: $body"
  if [ "$yes" != "--yes" ]; then
    read -r -p "确认重投？输入 YES：" ans
    [ "$ans" = "YES" ] || { echo "已取消"; return 1; }
  fi

  mqadmin sendMessage -n "$NS" -t "$TOPIC" -k "$order_no" -p "$body"
  echo "已重投到 $TOPIC。观察 order-service 日志中的「RocketMQ 延迟关单处理完成」。"
}

cmd_export() {
  mqadmin printMsg -n "$NS" -t "$DLQ" -d true -c UTF-8 -s '*' \
    -b 0 -e $(( $(date +%s) * 1000 + 60000 )) 2>/dev/null
}

case "${1:-}" in
  check) cmd_check ;;
  list) cmd_list ;;
  show) shift; cmd_show "$@" ;;
  replay) shift; cmd_replay "$@" ;;
  export) cmd_export ;;
  *)
    sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'
    exit 1
    ;;
esac
