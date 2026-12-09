#!/usr/bin/env bash
# ============================================================================
# 压测前体检 + Sentinel 规则管理
# ============================================================================
#
# 用法：
#   bash loadtest/prepare.sh                  # 只体检，不修改任何东西
#   bash loadtest/prepare.sh --raise-sentinel # 备份并临时清空压测会撞到的限流规则
#   bash loadtest/prepare.sh --restore-sentinel # 压测结束后恢复规则
#   bash loadtest/prepare.sh --stop-collectors  # 停掉 Filebeat/Logstash/Zipkin
#
# 为什么需要 --raise-sentinel：
#   项目默认在 Nacos 里配了这些规则（dataId 见下方 DATA_IDS）：
#     - 网关 api-order 50 QPS、api-public 200 QPS
#     - movie 同一 scheduleId 5 QPS（下单时 order 也会调这个接口）
#     - order → seat 熔断
#   不放开的话，压测很快会被 Sentinel 挡住，看到的「瓶颈」其实是限流器，
#   服务真实的容量还没摸到。
#
# 安全性：
#   - 只操作 Nacos 里这三个 dataId 的配置，不动代码、不动数据库
#   - 修改前会把原始内容备份到 loadtest/.backup/
#   - --restore-sentinel 用备份还原
#   - 不会自动改 Zipkin 采样率、不会自动停容器（除非显式传 --stop-collectors）
# ============================================================================

set -euo pipefail

# Windows 上 Python 默认按 GBK 写 stdout，解析 JSON 时统一用 UTF-8
export PYTHONIOENCODING=utf-8

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

GATEWAY="${GATEWAY:-http://127.0.0.1:8080}"
NACOS="${NACOS:-http://127.0.0.1:8848}"
NACOS_USER="${NACOS_USER:-nacos}"
NACOS_PASS="${NACOS_PASS:-nacos}"

GROUP="SENTINEL_GROUP"
BAK="$ROOT/loadtest/.backup"

# 压测会撞到的三份规则。网关的 api-groups 不需要动（它只是规则引用的定义）。
DATA_IDS=(
  sentinel-gateway-flow-rules
  sentinel-movie-hot-rules
  sentinel-order-degrade-rules
)

MODE="check"
for arg in "$@"; do
  case "$arg" in
    --raise-sentinel)   MODE="raise" ;;
    --restore-sentinel) MODE="restore" ;;
    --stop-collectors)  MODE="stop-collectors" ;;
    -h|--help)
      sed -n '2,32p' "$0"
      exit 0
      ;;
    *)
      echo "未知参数: $arg（--help 查看用法）"
      exit 1
      ;;
  esac
done

say()  { printf '%s\n' "$*"; }
head2() { printf '\n== %s ==\n' "$*"; }
ok()   { printf '  ✓ %s\n' "$*"; }
bad()  { printf '  ✗ %s\n' "$*"; }
warn() { printf '  ! %s\n' "$*"; }

# ---------------------------------------------------------------------------
# Nacos 配置读写
# ---------------------------------------------------------------------------

TOKEN=""
TOKEN="$(curl -s --max-time 3 -X POST "$NACOS/nacos/v3/auth/user/login" \
  -d "username=${NACOS_USER}&password=${NACOS_PASS}" 2>/dev/null \
  | sed -n 's/.*"accessToken":"\([^"]*\)".*/\1/p' || true)"

# 统一拿容器状态。docker inspect 在容器不存在时会往 stdout 吐一个换行，
# 直接 `|| echo missing` 会得到 "\nmissing"，所以这里先 strip 再补默认值。
container_state() {
  local state
  state="$(docker inspect -f '{{.State.Status}}' "$1" 2>/dev/null | tr -d '\r\n' || true)"
  [ -n "$state" ] || state="missing"
  printf '%s' "$state"
}

nacos_get() {
  local data_id="$1"
  if [ -n "$TOKEN" ]; then
    curl -s --max-time 3 -H "accessToken: $TOKEN" -G "$NACOS/nacos/v3/admin/cs/config" \
      --data-urlencode "dataId=$data_id" \
      --data-urlencode "groupName=$GROUP"
  else
    curl -s --max-time 3 -G "$NACOS/nacos/v3/admin/cs/config" \
      --data-urlencode "dataId=$data_id" \
      --data-urlencode "groupName=$GROUP"
  fi
}

# 从 Nacos 响应里取出配置内容。
# v3 的响应形如 {"code":0,"message":"success","data":"<配置文本>"}，
# 不同小版本里 data 也可能是 {"content":"..."}，两种都兼容。
json_content() {
  python -c '
import json, sys
raw = sys.stdin.buffer.read().decode("utf-8", "replace")
try:
    d = json.loads(raw)
except Exception:
    print("")
    sys.exit(0)
data = d.get("data")
if isinstance(data, dict):
    data = data.get("content", "")
print(data or "")
'
}

nacos_publish() {
  local data_id="$1"
  local content="$2"
  local -a args=(
    -s --max-time 5 -X POST "$NACOS/nacos/v3/admin/cs/config"
    --data-urlencode "dataId=$data_id"
    --data-urlencode "groupName=$GROUP"
    --data-urlencode "type=json"
    --data-urlencode "content=$content"
  )
  if [ -n "$TOKEN" ]; then
    args+=(-H "accessToken: $TOKEN")
  fi
  local resp
  resp="$(curl "${args[@]}")"
  if printf '%s' "$resp" | grep -q '"code":0'; then
    return 0
  fi
  bad "发布 $data_id 失败: $resp"
  return 1
}

# ---------------------------------------------------------------------------
# 体检
# ---------------------------------------------------------------------------

check_env() {
  head2 "工具与入口"

  if command -v k6 >/dev/null 2>&1; then
    ok "k6 $(k6 version 2>/dev/null | head -1)"
  else
    bad "未安装 k6。Windows 可用: winget install k6.k6"
  fi

  if command -v python >/dev/null 2>&1; then
    ok "python 可用（解析 Nacos JSON 用）"
  else
    bad "未找到 python，prepare.sh 无法解析 Nacos 配置"
  fi

  local health
  if health="$(curl -s --max-time 3 "$GATEWAY/actuator/health" 2>/dev/null)" \
     && printf '%s' "$health" | grep -q '"status":"UP"'; then
    ok "网关健康检查 UP: $GATEWAY"
  else
    bad "网关不可达或未就绪: $GATEWAY/actuator/health"
  fi

  head2 "容器状态"
  local c state
  for c in tc-mysql tc-redis tc-nacos tc-kafka tc-rocketmq tc-seata tc-gateway; do
    state="$(container_state "$c")"
    if [ "$state" = "running" ]; then
      ok "$c running"
    else
      bad "$c $state"
    fi
  done

  head2 "压测相关配置"

  if grep -q "fail-after-seat-lock: true" ticket-order-service/src/main/resources/application.yml 2>/dev/null; then
    bad "混沌开关 chaos.fail-after-seat-lock=true，压测结果会被污染"
  else
    ok "混沌开关已关闭"
  fi

  local sampling
  sampling="$(grep -A1 'sampling:' ticket-order-service/src/main/resources/application.yml 2>/dev/null \
    | grep 'probability:' | awk '{print $2}' | tr -d '\r' | head -1 || true)"
  if [ "${sampling:-}" = "1.0" ]; then
    warn "order-service 链路采样率是 1.0，高并发下 Zipkin 开销会明显影响结果（建议压测时改 0.1）"
  else
    ok "order-service 采样率 ${sampling:-未知}"
  fi

  # 容器模式下每个服务限制 512m 内存，order-service 在 GC 压力下会先到顶
  if grep -q "mem_limit: 512m" docker/docker-compose.yml 2>/dev/null; then
    warn "服务容器 mem_limit=512m（order-service 的 Seata/Feign 链路最容易先撞内存上限）"
  fi
}

# 数据容量和压测用户数量，直接从 MySQL 查
check_data() {
  head2 "数据容量"

  if [ "$(container_state tc-mysql)" != "running" ]; then
    warn "tc-mysql 未运行，跳过数据检查"
    return 0
  fi

  local pw
  pw="$(grep '^MYSQL_ROOT_PASSWORD=' docker/.env 2>/dev/null | cut -d= -f2- | tr -d '\r' || true)"
  pw="${pw:-root}"

  local free_seats lt_users
  free_seats="$(docker exec -i tc-mysql mysql -uroot -p"$pw" -N -e \
    "SELECT COUNT(*) FROM ticket_seat.seat WHERE status=0;" 2>/dev/null | tr -d '\r' || true)"
  lt_users="$(docker exec -i tc-mysql mysql -uroot -p"$pw" -N -e \
    "SELECT COUNT(*) FROM ticket_user.user WHERE username LIKE 'lt%';" 2>/dev/null | tr -d '\r' || true)"

  ok "免费座位: ${free_seats:-查询失败}"
  ok "压测用户（lt% 前缀）: ${lt_users:-查询失败}"

  if [ -n "${free_seats:-}" ] && [ "$free_seats" -lt 50 ] 2>/dev/null; then
    warn "免费座位不足 50 个，建议先执行 loadtest/seed-loadtest.sql 扩容"
  fi
}

# 打印当前 Sentinel 规则
show_sentinel() {
  head2 "Sentinel 规则（来自 Nacos）"
  local id content
  for id in "${DATA_IDS[@]}"; do
    # `|| true` 不能省：脚本开了 pipefail，Nacos 不可达时 curl 退出码 7
    # 会让整个赋值语句失败，set -e 直接终止脚本。
    content="$(nacos_get "$id" | json_content || true)"
    say "  --- $id"
    if [ -n "$content" ]; then
      printf '%s\n' "$content" | sed 's/^/      /'
    else
      warn "（空或读取失败；如果网关没起来，Sentinel 规则加载也可能不完整）"
    fi
  done
}

# ---------------------------------------------------------------------------
# 备份 / 放开 / 恢复
# ---------------------------------------------------------------------------

backup_rules() {
  mkdir -p "$BAK"
  local id content
  for id in "${DATA_IDS[@]}"; do
    if [ -f "$BAK/$id.json" ]; then
      say "  - 备份已存在，保留原始版本: $BAK/$id.json"
      continue
    fi
    # `|| true` 不能省：脚本开了 pipefail，Nacos 不可达时 curl 退出码 7
    # 会让整个赋值语句失败，set -e 直接终止脚本。
    content="$(nacos_get "$id" | json_content || true)"
    if [ -n "$content" ]; then
      printf '%s' "$content" > "$BAK/$id.json"
      ok "已备份 $id"
    else
      warn "$id 当前为空，未写备份"
    fi
  done
}

raise_sentinel() {
  head2 "临时放开 Sentinel 限流"
  backup_rules

  local id
  for id in "${DATA_IDS[@]}"; do
    # 空数组 = 该类型没有任何规则，等于关闭这一层限流。
    # Sentinel 的 Nacos 数据源会监听配置变化，通常 1~2 秒内生效，不用重启服务。
    if nacos_publish "$id" "[]"; then
      ok "$id -> []（已关闭）"
    fi
  done

  sleep 2
  head2 "生效确认"
  show_sentinel
  say ""
  say "  压测结束后执行: bash loadtest/prepare.sh --restore-sentinel"
}

restore_sentinel() {
  head2 "恢复 Sentinel 规则"
  local id file
  for id in "${DATA_IDS[@]}"; do
    file="$BAK/$id.json"
    if [ ! -f "$file" ]; then
      warn "没有备份 $file，跳过 $id（可去 Nacos 控制台手工恢复）"
      continue
    fi
    if nacos_publish "$id" "$(cat "$file")"; then
      ok "$id 已恢复"
    fi
  done
  sleep 1
  show_sentinel
}

stop_collectors() {
  head2 "停止日志/链路采集"
  # Zipkin 停掉后，服务端导出 span 会失败并打日志，反而增加一点开销。
  # 更推荐的做法是把 sampling.probability 调到 0.1 后重启服务；这里只是提供快捷方式。
  local c
  for c in tc-filebeat tc-logstash tc-zipkin; do
    if [ "$(container_state "$c")" = "running" ]; then
      docker stop "$c" >/dev/null && ok "已停止 $c"
    else
      warn "$c 未运行"
    fi
  done
  say ""
  say "  压测结束后恢复: docker start tc-filebeat tc-logstash tc-zipkin"
}

# ---------------------------------------------------------------------------
# 入口
# ---------------------------------------------------------------------------

case "$MODE" in
  check)
    check_env
    check_data
    show_sentinel
    head2 "下一步"
    say "  1. 如有限流拦截: bash loadtest/prepare.sh --raise-sentinel"
    say "  2. 座位不足:     source docker/.env && docker exec -i tc-mysql mysql -uroot -p\"\$MYSQL_ROOT_PASSWORD\" < loadtest/seed-loadtest.sql"
    say "  3. 开始压测:     k6 run loadtest/read.js"
    ;;
  raise)            check_env; raise_sentinel ;;
  restore)          restore_sentinel ;;
  stop-collectors)  stop_collectors ;;
esac
