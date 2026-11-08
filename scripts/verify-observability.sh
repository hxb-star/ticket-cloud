#!/usr/bin/env bash
# 观测栈验证：指标端点 / Prometheus targets / Grafana / ES / AlertManager / Kibana
# 任一项失败只标记，最后统一返回非 0。
set -uo pipefail

FAIL=0
ok()   { echo "  ✓ $1"; }
bad()  { echo "  ✗ $1"; FAIL=1; }

echo "== 1. 7 个服务的容器健康 =="
for entry in \
  "gateway:tc-gateway" \
  "user:tc-user-service" \
  "movie:tc-movie-service" \
  "seat:tc-seat-service" \
  "order:tc-order-service" \
  "payment:tc-payment-service" \
  "notification:tc-notification-service"; do
  name="${entry%%:*}"
  cname="${entry##*:}"
  status=$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$cname" 2>/dev/null || echo missing)
  [ "$status" = "healthy" ] && ok "$name ($cname)" || bad "$name ($cname) $status"
done

echo "== 2. Prometheus targets =="
if curl -fsS --max-time 3 "http://127.0.0.1:9090/-/healthy" >/dev/null 2>&1; then
  RESULT="?/?"
  # 服务刚重启时 Prometheus 还没抓完一轮（默认 15 秒），最多重试 6 次。
  for _ in 1 2 3 4 5 6; do
    RESULT=$(curl -s --max-time 5 "http://127.0.0.1:9090/api/v1/targets" | python -c "
import json,sys
d=json.loads(sys.stdin.buffer.read().decode('utf-8'))
ts=d['data']['activeTargets']
svc=[t for t in ts if t['labels'].get('job')=='ticket-services']
up=sum(1 for t in svc if t['health']=='up')
print(f'{up}/{len(svc)}')
" 2>/dev/null || echo "?/?")
    [ "$RESULT" = "7/7" ] && break
    sleep 5
  done
  if [ "$RESULT" = "7/7" ]; then ok "ticket-services $RESULT up"; else bad "ticket-services $RESULT up"; fi
else
  bad "Prometheus 未运行"
fi

echo "== 3. Grafana =="
GRAFANA=$(curl -s --max-time 3 "http://127.0.0.1:3000/api/health" 2>/dev/null || true)
if echo "$GRAFANA" | grep -q '"database": *"ok"'; then ok "Grafana 健康"; else bad "Grafana 异常：${GRAFANA:0:80}"; fi

echo "== 4. Elasticsearch =="
ES=$(curl -s --max-time 3 "http://127.0.0.1:9200/ticket-logs-*/_count" 2>/dev/null || true)
if [ -n "$ES" ]; then
  COUNT=$(echo "$ES" | python -c "
import json,sys
print(json.loads(sys.stdin.buffer.read().decode('utf-8')).get('count',0))
" 2>/dev/null || echo 0)
  [ "$COUNT" -gt 0 ] && ok "ticket-logs 文档数 $COUNT" || bad "ticket-logs 文档数为 0"
else
  bad "Elasticsearch 未运行或索引不存在"
fi

echo "== 5. AlertManager =="
code=$(curl -s -o /dev/null -w "%{http_code}" --max-time 3 "http://127.0.0.1:9093/-/healthy" 2>/dev/null)
code="${code:-000}"
[ "$code" = "200" ] && ok "AlertManager 健康" || bad "AlertManager http=$code"

echo "== 6. Kibana =="
KIBANA=$(curl -s --max-time 5 "http://127.0.0.1:5601/api/status" 2>/dev/null || true)
if echo "$KIBANA" | grep -q '"level": *"available"'; then ok "Kibana available"; else bad "Kibana 不可用"; fi

echo
if [ "$FAIL" -eq 0 ]; then
  echo "观测栈验证通过"
else
  echo "观测栈验证未通过"
  exit 1
fi
