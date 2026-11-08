#!/usr/bin/env bash
# 一屏查看：微服务健康、容器状态、Prometheus targets、ES 文档数。
# 任何一项失败只打印提示，不中断脚本。
set -uo pipefail

# Python 在 Windows 上默认按系统 locale（GBK）写 stdout，
# 中文字符会变成乱码。统一强制 UTF-8。
export PYTHONIOENCODING=utf-8

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [ -f docker/.env ]; then
  set -a
  . ./docker/.env
  set +a
fi

line() { echo "------------------------------------------------------------"; }

echo "== 微服务 =="
for entry in \
  "gateway:8080:tc-gateway" \
  "user:8081:tc-user-service" \
  "movie:8082:tc-movie-service" \
  "seat:8083:tc-seat-service" \
  "order:8085:tc-order-service" \
  "payment:8086:tc-payment-service" \
  "notification:8087:tc-notification-service"; do
  name="${entry%%:*}"
  rest="${entry#*:}"
  port="${rest%%:*}"
  cname="${rest##*:}"

  cstate=""
  if docker inspect "$cname" >/dev/null 2>&1; then
    # 已退出的容器不要显示最后一次健康检查结果，优先反映 State.Status。
    cstate=$(docker inspect -f '{{if and .State.Running .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$cname" 2>/dev/null || echo unknown)
    if [ "$cstate" = "healthy" ] || [ "$cstate" = "running" ]; then
      echo "  $name(:$port)  UP (container)"
      continue
    fi
  fi

  # 容器不存在或未健康时探测宿主端口；容器存在但异常时把状态带进输出，
  # 便于区分「已退出」和「从未启动过」。
  code=$(curl -s -o /dev/null -w "%{http_code}" --max-time 2 "http://127.0.0.1:$port/actuator/health" 2>/dev/null)
  code="${code:-000}"
  if [ -n "$cstate" ]; then
    if [ "$code" = "200" ]; then
      echo "  $name(:$port)  UP (host; container=$cstate)"
    else
      echo "  $name(:$port)  DOWN (container=$cstate, host http=$code)"
    fi
  elif [ "$code" = "200" ]; then
    echo "  $name(:$port)  UP"
  else
    echo "  $name(:$port)  DOWN (http=$code)"
  fi
done

line
echo "== 容器 =="
if docker info >/dev/null 2>&1; then
  docker ps -a --format '  {{.Names}}  {{.State}}  {{.Status}}' 2>/dev/null | sort || echo "  查询失败"
else
  echo "  Docker 未启动"
fi

line
echo "== Nacos 注册 =="
# Nacos 3.x 把 v2 管理 API 标记为 410 Gone，v3/admin 需要鉴权；
# v1 的 open API 仍然可用且不需要 token（实测）。
NACOS_JSON=$(curl -s --max-time 3 "http://127.0.0.1:8848/nacos/v1/ns/instance/list?serviceName=ticket-order-service&groupName=DEFAULT_GROUP" 2>/dev/null || true)
if [ -n "$NACOS_JSON" ] && echo "$NACOS_JSON" | grep -q '"hosts"'; then
  echo "$NACOS_JSON" | python -c "
import json,sys
try:
    d=json.loads(sys.stdin.buffer.read().decode('utf-8'))
    hosts=d.get('hosts') or []
    print(f'  ticket-order-service 实例数: {len(hosts)}')
    for h in hosts:
        print('   ', h.get('ip'), h.get('port'), 'healthy=' + str(h.get('healthy')))
except Exception as e:
    print('  解析失败:', e)
"
else
  echo "  Nacos API 不可用（版本差异），请打开控制台确认：http://127.0.0.1:8849"
fi

line
echo "== RocketMQ =="
if docker inspect tc-rocketmq >/dev/null 2>&1; then
  CLUSTER=$(MSYS_NO_PATHCONV=1 docker exec tc-rocketmq sh /home/rocketmq/rocketmq-5.3.2/bin/mqadmin clusterList \
    -n rocketmq-namesrv:9876 2>/dev/null | sed -n '1,4p' || true)
  if [ -n "$CLUSTER" ]; then echo "$CLUSTER"; else echo "  clusterList 失败"; fi

  MSYS_NO_PATHCONV=1 docker exec tc-rocketmq sh /home/rocketmq/rocketmq-5.3.2/bin/mqadmin consumerProgress \
    -n rocketmq-namesrv:9876 \
    -g "${ROCKETMQ_CONSUMER_GROUP:-ticket-order-timeout-consumer}" \
    2>/dev/null | sed -n '1,8p' || true

  MSYS_NO_PATHCONV=1 docker exec tc-rocketmq sh /home/rocketmq/rocketmq-5.3.2/bin/mqadmin topicList \
    -n rocketmq-namesrv:9876 2>/dev/null \
    | grep -E 'ticket-order-timeout|%DLQ%' || echo "  未找到 timeout/DLQ topic"

  echo
  bash "$ROOT/scripts/dlq.sh" check || true
else
  echo "  tc-rocketmq 未运行"
fi

line
echo "== Kafka DLT =="
if docker inspect tc-kafka >/dev/null 2>&1; then
  bash "$ROOT/scripts/kafka-dlq.sh" check || true
else
  echo "  tc-kafka 未运行"
fi

line
echo "== Prometheus =="
if curl -fsS --max-time 3 "http://127.0.0.1:9090/-/healthy" >/dev/null 2>&1; then
  curl -s --max-time 3 "http://127.0.0.1:9090/api/v1/targets" | python -c "
import json,sys
try:
    d=json.loads(sys.stdin.buffer.read().decode('utf-8'))
    ts=d['data']['activeTargets']
    up=sum(1 for t in ts if t['health']=='up')
    down=sum(1 for t in ts if t['health']!='up')
    print(f'  targets: up={up} down={down}')
    for t in ts:
        if t['health']!='up':
            print('   DOWN:', t['labels'].get('job'), t['labels'].get('application',''), t.get('lastError',''))
except Exception as e:
    print('  解析失败:', e)
"
else
  echo "  Prometheus 未运行"
fi

line
echo "== Elasticsearch =="
COUNT=$(curl -s --max-time 3 "http://127.0.0.1:9200/ticket-logs-*/_count" 2>/dev/null || true)
if [ -n "$COUNT" ]; then
  echo "$COUNT" | python -c "
import json,sys
try:
    d=json.loads(sys.stdin.buffer.read().decode('utf-8'))
    print('  ticket-logs 文档数:', d.get('count','?'))
except Exception:
    print('  ticket-logs 索引尚不存在（还没有日志写入）')
"
else
  echo "  Elasticsearch 未运行"
fi

line
echo "== 关键地址 =="
echo "  Gateway      http://127.0.0.1:8080"
echo "  RocketMQ     NS 127.0.0.1:9876 / gRPC 127.0.0.1:18081"
echo "  Nacos 控制台  http://127.0.0.1:8849"
echo "  Zipkin       http://127.0.0.1:9411"
echo "  Prometheus   http://127.0.0.1:9090"
echo "  Grafana      http://127.0.0.1:3000  (admin/admin)"
echo "  Kibana       http://127.0.0.1:5601"
echo "  AlertManager http://127.0.0.1:9093"
