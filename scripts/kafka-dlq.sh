#!/usr/bin/env bash
# Kafka 死信队列工具（ticket.payment.succeeded.DLT）。
# DLT 没有消费者，脚本直接读 topic：
#   scripts/kafka-dlq.sh check             检查 DLT 是否为空（非空退出码 1）
#   scripts/kafka-dlq.sh list              查看分区、offset 与保留策略
#   scripts/kafka-dlq.sh show [orderNo]    查看死信（含 kafka_dlt-* 异常头），可按订单号过滤
#   scripts/kafka-dlq.sh replay <orderNo>  重投到 ticket.payment.succeeded（需输入 YES）
#   scripts/kafka-dlq.sh replay <orderNo> --yes  跳过确认
#   scripts/kafka-dlq.sh export            导出全部死信（可重定向到文件）
#
# 处理原则：
# - DLT 里的消息都是「微信已收款、本地订单不可结算」（订单已取消或不存在），
#   重投只会再进 DLT，应该走人工退款，不要自动重投。
# - 消费者以 PENDING_PAYMENT → PAID 的条件 UPDATE 做幂等，重复投递不会重复改单。
set -euo pipefail

# Windows 控制台默认 GBK，Python 输出中文会乱码。
export PYTHONIOENCODING=utf-8

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [ -f docker/.env ]; then
  set -a
  # shellcheck disable=SC1091
  . ./docker/.env
  set +a
fi

CONTAINER="tc-kafka"
# 用容器内 listener：PLAINTEXT 广播的是 127.0.0.1:9092，容器里的客户端连不上。
BOOTSTRAP="kafka:9094"
SRC_TOPIC="${KAFKA_PAYMENT_TOPIC:-ticket.payment.succeeded}"
DLT_TOPIC="${SRC_TOPIC}.DLT"
KAFKA_BIN="/opt/kafka/bin"
# 死信是存量数据，读全量后靠 timeout 退出。
CONSUME_TIMEOUT_MS=8000

# MSYS_NO_PATHCONV：Git Bash 会把 /opt/kafka/... 改写成 C:/... 路径。
kexec() {
  MSYS_NO_PATHCONV=1 docker exec "$CONTAINER" "$@"
}

kexec_stdin() {
  MSYS_NO_PATHCONV=1 docker exec -i "$CONTAINER" "$@"
}

die() { echo "✗ $*" >&2; exit 1; }

require_container() {
  docker inspect "$CONTAINER" >/dev/null 2>&1 || die "$CONTAINER 未运行，先执行 scripts/start-infra.sh"
}

# --time -2 = earliest，-1 = latest。输出 topic:partition:offset。
offsets_at() {
  kexec "$KAFKA_BIN/kafka-get-offsets.sh" --bootstrap-server "$BOOTSTRAP" \
    --topic "$DLT_TOPIC" --time "$1" 2>/dev/null || true
}

# 存量 = Σ(latest - earliest)。不能直接用 latest：
# 消息过了保留期被清理后 latest 不会归零，会永久误报。
dlt_count() {
  local earliest latest
  earliest=$(offsets_at -2)
  latest=$(offsets_at -1)
  [ -n "$latest" ] || { echo 0; return; }
  python -c '
import sys

def by_partition(raw):
    out = {}
    for line in raw.strip().splitlines():
        parts = line.rsplit(":", 2)
        if len(parts) == 3 and parts[2].isdigit():
            out[(parts[0], parts[1])] = int(parts[2])
    return out

earliest = by_partition(sys.argv[1])
latest = by_partition(sys.argv[2])
print(sum(max(off - earliest.get(k, off), 0) for k, off in latest.items()))
' "$earliest" "$latest"
}

# 只读 value（每条消息一行 JSON），用于按 orderNo 过滤和重投。
consume_values() {
  kexec "$KAFKA_BIN/kafka-console-consumer.sh" --bootstrap-server "$BOOTSTRAP" \
    --topic "$DLT_TOPIC" --from-beginning --timeout-ms "$CONSUME_TIMEOUT_MS" 2>/dev/null || true
}

# 带 kafka_dlt-original-topic/partition/offset 和异常堆栈的头，供人工取证。
consume_with_headers() {
  kexec "$KAFKA_BIN/kafka-console-consumer.sh" --bootstrap-server "$BOOTSTRAP" \
    --topic "$DLT_TOPIC" --from-beginning --timeout-ms "$CONSUME_TIMEOUT_MS" \
    --formatter-property print.headers=true \
    --formatter-property print.key=true \
    --formatter-property key.separator=' | ' 2>/dev/null || true
}

filter_by_order() {
  python -c '
import json, sys

target = sys.argv[1]
for line in sys.stdin:
    raw = line.rstrip("\n")
    try:
        event = json.loads(raw)
    except ValueError:
        continue  # 非 JSON 的毒消息只能靠 show / export 看
    if str(event.get("orderNo")) == target:
        # 输出原始行而不是重新序列化：重投要尽量保持原消息体不变。
        print(raw)
' "$1"
}

cmd_check() {
  require_container
  local count
  count=$(dlt_count)
  if [ "$count" -eq 0 ]; then
    echo "DLT 为空: $DLT_TOPIC"
    return 0
  fi
  echo "✗ DLT 非空: $DLT_TOPIC 共 $count 条消息"
  echo "  查看: scripts/kafka-dlq.sh show"
  echo "  定位: scripts/kafka-dlq.sh show <orderNo>"
  return 1
}

cmd_list() {
  require_container
  echo "== $DLT_TOPIC =="
  kexec "$KAFKA_BIN/kafka-topics.sh" --bootstrap-server "$BOOTSTRAP" \
    --describe --topic "$DLT_TOPIC" 2>&1 || die "topic 不存在或 Kafka 不可用"

  echo
  echo "== 保留策略（未显式设置时用 broker 默认值） =="
  kexec "$KAFKA_BIN/kafka-configs.sh" --bootstrap-server "$BOOTSTRAP" \
    --entity-type topics --entity-name "$DLT_TOPIC" --describe 2>&1 || true

  echo
  echo "== offset =="
  echo "  earliest:"
  offsets_at -2 | sed 's/^/    /'
  echo "  latest:"
  offsets_at -1 | sed 's/^/    /'
  echo
  echo "  存量: $(dlt_count) 条"
}

cmd_show() {
  require_container
  local order_no="${1:-}"
  if [ -z "$order_no" ]; then
    local out
    out=$(consume_with_headers)
    [ -n "$out" ] || { echo "DLT 为空: $DLT_TOPIC"; return 0; }
    echo "$out"
    return 0
  fi

  local out
  out=$(consume_values | filter_by_order "$order_no")
  [ -n "$out" ] || die "DLT 中未找到 orderNo=$order_no（消息可能已被保留策略清理，或不是支付事件）"
  echo "$out"
}

cmd_replay() {
  local order_no="${1:-}"
  local yes="${2:-}"
  [ -n "$order_no" ] || die "用法: scripts/kafka-dlq.sh replay <orderNo> [--yes]"
  require_container

  # 同一条消息可能重试多次，取最后一条（最新一次失败记录）。
  local body
  body=$(consume_values | filter_by_order "$order_no" | tail -1)
  [ -n "$body" ] || die "DLT 中未找到 orderNo=$order_no"

  echo "将重投: orderNo=$order_no"
  echo "BODY: $body"
  echo "提示: DLT 消息对应的订单已取消或不存在，应走人工退款，重投不会成功。"
  if [ "$yes" != "--yes" ]; then
    read -r -p "确认重投？输入 YES：" ans
    [ "$ans" = "YES" ] || { echo "已取消"; return 1; }
  fi

  # key=orderNo，保持与原生产端一致的分区语义。
  printf '%s\t%s\n' "$order_no" "$body" | kexec_stdin "$KAFKA_BIN/kafka-console-producer.sh" \
    --bootstrap-server "$BOOTSTRAP" --topic "$SRC_TOPIC" \
    --reader-property parse.key=true --reader-property key.separator=$'\t'
  echo "已重投到 $SRC_TOPIC。观察 order-service 日志中的「订单已支付并完成扣款」。"
}

cmd_export() {
  require_container
  consume_with_headers
}

case "${1:-}" in
  check) cmd_check ;;
  list) cmd_list ;;
  show) shift; cmd_show "$@" ;;
  replay) shift; cmd_replay "$@" ;;
  export) cmd_export ;;
  *)
    sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'
    exit 1
    ;;
esac
