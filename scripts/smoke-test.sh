#!/usr/bin/env bash
# 端到端冒烟：注册 -> 登录 -> 查片 -> 查场次 -> 选座 -> 下单 -> 支付 -> 验证
# 每次运行都注册一个随机用户，避免受前面演练留下的未支付订单影响。
set -euo pipefail

# Windows 上 Python 默认按 GBK 写 stdout，中文会乱码。
export PYTHONIOENCODING=utf-8

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

GATEWAY="http://127.0.0.1:8080"
PASSWORD="123456"
USERNAME="smoke$(date +%s)"

fail() {
  echo "✗ $1"
  [ -n "${2:-}" ] && echo "$2"
  exit 1
}

# 解析 JSON：用 buffer 读取并按 UTF-8 解码，避开 Windows 控制台 GBK。
jget() {
  # $1 = python 表达式，作用于变量 d（整个响应）
  python -c "
import json,sys
d=json.loads(sys.stdin.buffer.read().decode('utf-8'))
print($1)
"
}

echo "== 1. 注册用户 $USERNAME =="
# ⚠ nickname 必须用纯 ASCII。Windows 控制台/脚本是 GBK 时，中文字面量会被
# 按 GBK 字节发出去，Spring 收到非法 UTF-8 直接 500（实测）。
RESP=$(curl -s -X POST "$GATEWAY/api/user/register" \
  -H "Content-Type: application/json" \
  -d "{\"username\":\"$USERNAME\",\"password\":\"$PASSWORD\",\"nickname\":\"smoke\"}")
REG_CODE=$(echo "$RESP" | jget "d['code']" 2>/dev/null || echo "")
[ "$REG_CODE" = "200" ] || fail "注册失败" "$RESP"

echo "== 2. 登录 =="
LOGIN=$(curl -s -X POST "$GATEWAY/api/user/login" \
  -H "Content-Type: application/json" \
  -d "{\"username\":\"$USERNAME\",\"password\":\"$PASSWORD\"}")
TOKEN=$(echo "$LOGIN" | jget "d['data']['token']") || fail "登录失败" "$LOGIN"
USER_ID=$(echo "$LOGIN" | jget "d['data']['userId']")
echo "  userId=$USER_ID"

echo "== 3. 查影片列表 =="
MOVIES=$(curl -s "$GATEWAY/api/movie/list")
echo "$MOVIES" | jget "len(d['data'])" >/dev/null || fail "影片列表异常" "$MOVIES"
echo "  影片数: $(echo "$MOVIES" | jget "len(d['data'])")"

echo "== 4. 找一个有空位的场次 =="
SCHEDULE_ID=""
FREE_SEATS=""
for sid in 1 2 3 4 5 6 7 8; do
  MAP=$(curl -s "$GATEWAY/api/seat/map/$sid")
  SEATS=$(echo "$MAP" | jget "','.join(str(s['seatId']) for s in d['data']['seats'] if s['status']==0)" 2>/dev/null || true)
  if [ -n "$SEATS" ]; then
    SCHEDULE_ID=$sid
    FREE_SEATS=$SEATS
    break
  fi
done
[ -n "$SCHEDULE_ID" ] || fail "所有场次都没有空位（等 15 分钟座位 TTL 到期后重试）"
echo "  scheduleId=$SCHEDULE_ID 候选座位: $FREE_SEATS"

echo "== 5. 下单 =="
# 数据库显示可选、但 Redis 里可能还留着 Seata 回滚后未清理的占位（TTL 15 分钟）。
# 所以按顺序试前 5 个空位，直到有一个真正锁成功。
ORDER_NO=""
CREATE=""
IFS=',' read -ra SEAT_ARR <<< "$FREE_SEATS"
TRIED=0
for SEAT_ID in "${SEAT_ARR[@]}"; do
  TRIED=$((TRIED + 1))
  [ "$TRIED" -gt 5 ] && break

  CREATE=$(curl -s -X POST "$GATEWAY/api/order" \
    -H "Content-Type: application/json" \
    -H "Authorization: Bearer $TOKEN" \
    -d "{\"scheduleId\":$SCHEDULE_ID,\"seatIds\":[$SEAT_ID]}")
  ORDER_NO=$(echo "$CREATE" | jget "d['data']['orderNo']" 2>/dev/null || echo "")
  if [ -n "$ORDER_NO" ]; then
    echo "  orderNo=$ORDER_NO (seatId=$SEAT_ID)"
    break
  fi
  REASON=$(echo "$CREATE" | jget "d['message']" 2>/dev/null || echo "未知错误")
  echo "  座位 $SEAT_ID 不可用：$REASON"
done
[ -n "$ORDER_NO" ] || fail "下单失败（已尝试前 $TRIED 个空位）" "$CREATE"

echo "== 6. 支付 =="
PREPAY=$(curl -s -X POST "$GATEWAY/api/payment/prepay" \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer $TOKEN" \
  -d "{\"orderNo\":\"$ORDER_NO\"}")
PREPAY_CODE=$(echo "$PREPAY" | jget "d['code']")
[ "$PREPAY_CODE" = "200" ] || fail "获取支付二维码失败" "$PREPAY"
PAYMENT_NO=$(echo "$PREPAY" | jget "d['data']['paymentNo']")
echo "  paymentNo=$PAYMENT_NO"

PAY=$(curl -s -X POST "$GATEWAY/api/payment/mock/$PAYMENT_NO/pay" \
  -H "Authorization: Bearer $TOKEN")
PAY_CODE=$(echo "$PAY" | jget "d['code']")
[ "$PAY_CODE" = "200" ] || fail "模拟扫码支付失败" "$PAY"
echo "  已模拟扫码支付"

echo "== 7. 验证订单状态 =="
STATUS=""
for i in $(seq 1 10); do
  sleep 1
  ORDER=$(curl -s "$GATEWAY/api/order/$ORDER_NO" -H "Authorization: Bearer $TOKEN")
  STATUS=$(echo "$ORDER" | jget "d['data']['status']")
  [ "$STATUS" = "PAID" ] && break
done
[ "$STATUS" = "PAID" ] || fail "订单状态不是 PAID，而是 $STATUS" "$ORDER"
echo "  订单状态: $STATUS"

echo "== 8. 链路追踪 =="
TRACE=$(grep -a "$ORDER_NO" logs/ticket-order-service.json 2>/dev/null \
  | grep -a -o '"traceId":"[0-9a-f]*"' | head -1 | cut -d'"' -f4 || true)
if [ -n "${TRACE:-}" ]; then
  echo "  traceId=$TRACE"
  echo "  Zipkin: http://127.0.0.1:9411/trace/$TRACE"
else
  echo "  未从日志里取到 traceId（检查 logs/ticket-order-service.json 是否存在）"
fi

echo
echo "冒烟测试通过"
