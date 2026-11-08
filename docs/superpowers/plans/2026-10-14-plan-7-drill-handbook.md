# ticket_cloud 计划 7：可复现演练手册与脚本 实现计划

> **历史记录（2026-10-23）：** 手册中「延迟关单」的演示已被
> [plan 8](2026-10-23-plan-8-rocketmq-delay-close.md) 改为 RocketMQ 定时消息。
> 本文件保留原始编写记录。

> **面向 AI 代理的工作者：** 本计划产出的是**文档和运维脚本**，不是业务代码。
> 按任务顺序编写，最后必须实际执行一遍脚本验证。

**目标：** 把计划 1–6 的所有能力整理成一份**别人照着做就能复现**的演练手册，
并配套一组脚本：环境检查、构建、启动/停止、状态查看、冒烟测试、重置数据、可观测性验证。

**产物：**

| 文件 | 说明 |
|---|---|
| `README.md` | 项目入口：一句话介绍 + 快速开始 + 指向手册 |
| `docs/演练手册.md` | 14 章正文 + 3 个附录 |
| `scripts/env-check.sh` | 环境与端口检查 |
| `scripts/build.sh` | 构建（可选跳过测试） |
| `scripts/start-infra.sh` | 启动中间件（可选可观测栈） |
| `scripts/stop-infra.sh` | 停止中间件（保留数据） |
| `scripts/start-services.sh` | 启动 7 个微服务并等待健康 |
| `scripts/stop-services.sh` | 按端口停止微服务 |
| `scripts/status.sh` | 全局状态一屏输出 |
| `scripts/smoke-test.sh` | 端到端购票冒烟 |
| `scripts/verify-observability.sh` | 指标/日志/告警三项验证 |
| `scripts/reset-data.sh` | ⚠ 删除所有数据卷（需二次确认） |

**依据：** 计划 1–6 的全部实施记录。

**前置：**
- 计划 1–6 已完成
- 编写脚本时环境可以不在运行（脚本自身负责启动）
- 各脚本必须在 **Git Bash（Windows）** 下可用；纯 Linux 下也要能跑

---

## 已核实的运行事实（写手册时必须与之一致）

| 项 | 值 |
|---|---|
| 服务端口 | gateway 8080 / user 8081 / movie 8082 / seat 8083（可再起 8084）/ order 8085 / payment 8086 / notification 8087 |
| 中间件端口 | MySQL 3307 / Redis 6379 / Nacos 8848（控制台 8849）/ Seata 8091 / Sentinel 8858 / Zipkin 9411 / Kafka 9092 |
| 可观测端口 | ES 9200 / Kibana 5601 / Logstash 无宿主端口 / Filebeat 无宿主端口 / Prometheus 9090 / Grafana 3000 / AlertManager 9093 |
| 容器名 | 前缀 `tc-`：`tc-mysql`、`tc-redis`、`tc-nacos`、`tc-seata`、`tc-sentinel`、`tc-zipkin`、`tc-kafka`、`tc-elasticsearch`、`tc-kibana`、`tc-logstash`、`tc-filebeat`、`tc-prometheus`、`tc-grafana`、`tc-alertmanager`、`tc-kafka-exporter`、`tc-mysqld-exporter`、`tc-redis-exporter` |
| 种子用户 | `alice` / `bob`，密码都是 `123456`，初始余额 1000 |
| 种子场次 | 场次 1：星际穿越，45.00 元；每个场次 48 个座位 |
| 健康检查 | `GET http://127.0.0.1:<port>/actuator/health` |
| 指标端点 | `GET http://127.0.0.1:<port>/actuator/prometheus` |
| 服务启动方式 | 从项目根 `java -jar ticket-<service>/target/*.jar`，日志写 `logs/*.json` |
| 数据卷 | `mysql-data` `redis-data` `nacos-data` `kafka-data` `es-data` `grafana-data` |

**必须写进手册的 8 个「坑」**（全部来自实际执行）：

1. Nacos 3.x 启动必须有三个 auth 环境变量，缺一个 exit 255
2. Seata 的 Nacos 注册中心与 nacos-client 3.x 不兼容 → 用 file registry
3. 网关 JWT 过滤器不能用 `scanBasePackages="com.ticketcloud"`（全局异常处理会吞掉 `BlockException`）
4. Sentinel 规则只能由 Nacos 下发；代码里 `ApplicationRunner` 再 loadRules 会覆盖它
5. Feign 调用要单独引 `feign-micrometer` 才有 span
6. `RReliableQueue` 是 Redisson PRO 功能，社区版用 `RDelayedQueue`
7. Kafka 只广播 127.0.0.1:9092，compose 内客户端要另开 INTERNAL listener（9094）
8. Prometheus 的 `_created` 保留后缀会被静默剥掉

---

## 任务 1：编写运维脚本

**目录：** `scripts/`

### 通用约定

- 每个脚本开头：
  ```bash
  #!/usr/bin/env bash
  set -euo pipefail
  ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
  ```
- 所有输出用中文，命令保持英文
- 脚本要**幂等**：重复执行不报错
- 停止类脚本找不到进程时返回成功，不算失败
- 不在脚本里 `git commit`、不删除数据卷（除了 `reset-data.sh`，且必须二次确认）

- [x] **步骤 1：`scripts/env-check.sh`**

检查并逐项打印：

```bash
#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
FAIL=0

echo "== JDK =="
java -version 2>&1 | head -1 || { echo "缺少 java"; FAIL=1; }
JAVA_MAJOR=$(java -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -1)
[ "${JAVA_MAJOR:-0}" -ge 17 ] || { echo "需要 JDK 17+，当前 ${JAVA_MAJOR:-未知}"; FAIL=1; }

echo "== Maven =="
mvn -version 2>&1 | head -1 || { echo "缺少 mvn"; FAIL=1; }

echo "== Docker =="
docker info >/dev/null 2>&1 || { echo "Docker Desktop 未启动"; FAIL=1; }

echo "== 端口占用 =="
for p in 8080 8081 8082 8083 8085 8086 8087 3307 6379 8848 8849 8091 8858 9411 9092 9200 5601 9090 3000 9093; do
  if netstat -ano 2>/dev/null | grep -q "LISTENING.*:$p "; then
    echo "  端口 $p 已被占用"
  fi
done

echo
[ "$FAIL" -eq 0 ] && echo "环境检查通过" || { echo "环境检查未通过"; exit 1; }
```

> Linux 下 `netstat` 不一定有；脚本里对 `netstat` 缺失要容忍（`2>/dev/null || true`），
> 不把「查不到端口」当成失败。

- [x] **步骤 2：`scripts/build.sh`**

```bash
#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

SKIP_TESTS=0
[ "${1:-}" = "--skip-tests" ] && SKIP_TESTS=1

echo "== 停止正在运行的服务（clean 会被 jar 文件锁阻塞） =="
"$ROOT/scripts/stop-services.sh" || true

if [ "$SKIP_TESTS" -eq 1 ]; then
  echo "== mvn clean install -DskipTests =="
  mvn -q clean install -DskipTests
else
  echo "== mvn clean install =="
  mvn -q clean install
fi

echo "构建完成"
```

- [x] **步骤 3：`scripts/start-infra.sh`**

```bash
#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/docker"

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
for i in $(seq 1 60); do
  MYSQL=$(docker inspect -f '{{.State.Health.Status}}' tc-mysql 2>/dev/null || echo starting)
  REDIS=$(docker inspect -f '{{.State.Health.Status}}' tc-redis 2>/dev/null || echo starting)
  [ "$MYSQL" = "healthy" ] && [ "$REDIS" = "healthy" ] && break
  sleep 2
done
echo "MySQL=$MYSQL Redis=$REDIS"

if [ "$WITH_OBS" -eq 1 ]; then
  echo "== 等待 Elasticsearch 健康（首次启动约 30-60 秒） =="
  for i in $(seq 1 90); do
    ES=$(docker inspect -f '{{.State.Health.Status}}' tc-elasticsearch 2>/dev/null || echo starting)
    [ "$ES" = "healthy" ] && break
    sleep 2
  done
  echo "Elasticsearch=$ES"
fi

echo "中间件就绪"
```

- [x] **步骤 4：`scripts/stop-infra.sh`**

```bash
#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/docker"
# stop 不删除容器和数据卷；要清空数据用 reset-data.sh
docker compose --profile observability stop
echo "中间件已停止（数据保留）"
```

- [x] **步骤 5：`scripts/start-services.sh`**

要求：
- 如果 target 下没有 jar，提示先跑 `build.sh`
- 用 `nohup java -jar ... > /tmp/tc/<name>.log 2>&1 &` 启动（日志同时由 logback 写 `logs/*.json`）
- 依次等待 7 个 `/actuator/health` 返回 200，超时 120 秒
- 任何一个超时都打印该服务的日志末尾 30 行并退出 1

启动顺序：user → movie → seat → order → payment → notification → gateway
（网关最后，避免启动瞬间把请求打到未就绪的服务）

```bash
#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
mkdir -p /tmp/tc

SERVICES=(
  "ticket-user-service:8081"
  "ticket-movie-service:8082"
  "ticket-seat-service:8083"
  "ticket-order-service:8085"
  "ticket-payment-service:8086"
  "ticket-notification-service:8087"
  "ticket-gateway:8080"
)

for entry in "${SERVICES[@]}"; do
  name="${entry%%:*}"
  port="${entry##*:}"
  jar="$ROOT/$name/target/$name-1.0.0-SNAPSHOT.jar"
  if [ ! -f "$jar" ]; then
    echo "缺少 $jar，请先执行 scripts/build.sh"
    exit 1
  fi
  # netstat 的输出顺序是「地址 ... LISTENING PID」，必须先 grep LISTENING 再匹配端口
  if netstat -ano 2>/dev/null | grep LISTENING | grep -q ":$port "; then
    echo "$name 已在 $port 运行，跳过"
    continue
  fi
  echo "启动 $name (:$port)"
  nohup java -jar "$jar" > "/tmp/tc/$name.log" 2>&1 &
done

echo "== 等待健康检查 =="
for entry in "${SERVICES[@]}"; do
  name="${entry%%:*}"
  port="${entry##*:}"
  ok=0
  for i in $(seq 1 60); do
    if curl -fsS "http://127.0.0.1:$port/actuator/health" >/dev/null 2>&1; then ok=1; break; fi
    sleep 2
  done
  if [ "$ok" -eq 1 ]; then
    echo "  $name:$port OK"
  else
    echo "  $name:$port 启动失败，日志末尾："
    tail -30 "/tmp/tc/$name.log" || true
    exit 1
  fi
done
echo "全部服务已启动"
```

- [x] **步骤 6：`scripts/stop-services.sh`**

Windows 用 `taskkill`，Linux 用 `kill`：

```bash
#!/usr/bin/env bash
set -euo pipefail

PORTS=(8080 8081 8082 8083 8084 8085 8086 8087)

for p in "${PORTS[@]}"; do
  if command -v netstat >/dev/null 2>&1; then
    PID=$(netstat -ano 2>/dev/null | grep LISTENING | grep -E ":$p\b" | awk '{print $5}' | head -1 || true)
  else
    PID=""
  fi
  [ -z "${PID:-}" ] && continue
  if command -v taskkill >/dev/null 2>&1; then
    taskkill //F //PID "$PID" >/dev/null 2>&1 || true
  else
    kill -9 "$PID" >/dev/null 2>&1 || true
  fi
  echo "已停止端口 $p 上的进程 ($PID)"
done
echo "微服务已停止"
```

- [x] **步骤 7：`scripts/status.sh`**

一屏输出：
1. 7 个服务的端口 + health
2. 容器状态（`docker ps --format`）
3. Nacos 注册实例数（`curl 'http://127.0.0.1:8848/nacos/v3/admin/ns/instance/list?serviceName=ticket-order-service&namespaceId=public'` —— 版本不同路径可能变，失败就提示看控制台 8849）
4. Prometheus targets 汇总（`/api/v1/targets`，统计 up/down）
5. ES 文档数（`/_count`，失败说明可观测栈没起）

每项失败只打印提示，不中断整个脚本。

- [x] **步骤 8：`scripts/smoke-test.sh`**

完整走一遍：
1. 登录 alice，取 token
2. `GET /api/movie/list`
3. `GET /api/schedule/1`（拿价格）
4. `GET /api/seat/map/1`（找第一个 status=0 的座位）
5. `POST /api/order`（scheduleId=1，该座位）
6. `POST /api/payment`（带 orderNo）
7. `GET /api/order/<orderNo>`，断言 `status=PAID`
8. 从 `logs/ticket-order-service.json` 取最后一次 traceId，打印出来供手工去 Zipkin 查

要求：
- 每一步失败都打印响应体并退出 1
- 用 `python -c` 解析 JSON（本机已有 Python 3.12），不要依赖 jq
- 不写死座位号（前面的演练可能已把它锁了）

- [x] **步骤 9：`scripts/verify-observability.sh`**

逐项检查并打印结论：

| 检查 | 命令 | 通过条件 |
|---|---|---|
| 7 个指标端点 | `curl /actuator/prometheus` | HTTP 200 |
| Prometheus targets | `/api/v1/targets` | `ticket-services` 全部 up |
| Grafana | `/api/health` | `database: ok` |
| ES 索引 | `/_cat/indices/ticket-logs-*` | 至少一个索引 |
| ES 文档数 | `/_count` | `count > 0` |
| AlertManager | `/-/healthy` | HTTP 200 |
| Kibana | `/api/status` | `level: available` |

任一项失败只标红，最后统一返回非 0。

- [x] **步骤 10：`scripts/reset-data.sh`**

**破坏性脚本，必须二次确认**：

```bash
#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

cat <<'EOF'
⚠ 这会删除以下 Docker 卷中的全部数据：
  mysql-data / redis-data / nacos-data / kafka-data / es-data / grafana-data
不可恢复。服务日志也会一起清空。
EOF

read -r -p "确认请输入 YES：" ANSWER
[ "$ANSWER" = "YES" ] || { echo "已取消"; exit 1; }

cd "$ROOT/docker"
docker compose --profile observability down -v
rm -rf "$ROOT/logs"
echo "数据已清空。下次启动会重新执行 init-sql 并重建队列/索引。"
```

> `rm -rf logs` 是用户明确要求清空时的动作；脚本本身带确认。
> 执行这个脚本属于红线操作，AI 不得代为执行。

- [x] **步骤 11：给脚本加可执行位并自检**

```bash
chmod +x scripts/*.sh
bash -n scripts/*.sh   # 语法检查，不执行
```

预期：全部无输出（`bash -n` 通过）。

---

## 任务 2：手册第 1–7 章

**文件：** `docs/演练手册.md`

### 统一章节模板

```markdown
## 第 N 章：标题

**本章目标：** 一句话。
**前置：** 需要哪些东西已经在跑。
**预计耗时：** X 分钟。

### N.1 操作步骤
（命令 + 预期输出）

### N.2 你应该看到什么
（截图位置/终端输出/页面上的现象）

### N.3 原理
（为什么这样做；对应哪个技术点）

### N.4 常见问题
（症状 → 原因 → 处置）
```

- [x] **步骤 1：开头部分**

包含：
- 这个项目是什么、给谁看
- 快速开始（三条命令：`env-check` → `start-infra --with-observability` → `build` → `start-services` → `smoke-test`）
- 全部地址表（见附录 A）
- 阅读路线：只想学某个技术点 → 直接跳到对应章节

- [x] **步骤 2：第 1 章 环境准备**

内容：
- JDK 17、Maven 3.9、Docker Desktop 版本要求
- Windows 特有：控制台 GBK、Git Bash、`MSYS_NO_PATHCONV`
- 端口清单与冲突排查（本机 3306 常被占用，所以 MySQL 用 3307）
- 内存建议：核心中间件约 3GB，加可观测栈约 8GB
- 运行 `scripts/env-check.sh`

**预期输出：** `环境检查通过`

- [x] **步骤 3：第 2 章 项目结构与边界**

内容：
- 7 个服务 + common 的职责表（端口、数据库、依赖方向）
- 边界铁律：服务只能通过 Feign/Kafka 通信，不得跨库
- `ticket-common` 里有什么（Result、BusinessException、FeignTraceInterceptor、logback JSON）
- 为什么 gateway 不能引 `spring-boot-starter-web`（WebFlux 栈）

**观察点：** `mvn -q -pl ticket-order-service dependency:tree | grep -E "seata|sleuth"` 说明技术栈位置。

- [x] **步骤 4：第 3 章 启动中间件**

内容：
- `docker compose up -d`（核心 7 个容器）
- `docker compose --profile observability up -d`（可观测 10 个）
- 每个容器的用途、端口、健康检查方式
- Nacos 控制台 `http://127.0.0.1:8849`（用户名/密码初始化流程）
- 启动顺序与依赖（seata 依赖 nacos；logstash 依赖 es）
- **三个必填的 Nacos auth 变量**（实施记录里的坑）
- Kafka 双 listener（9092 宿主机 / 9094 compose 内）
- 用 `scripts/start-infra.sh` 一键启动

**预期输出：** 17 个容器 Up；`tc-elasticsearch` healthy。

- [x] **步骤 5：第 4 章 启动微服务与注册发现**

内容：
- `scripts/build.sh` → 8 个 jar
- `scripts/start-services.sh` → 7 个服务依次就绪
- 在 Nacos 控制台「服务列表」看到 7 个服务
- `curl /actuator/health` 逐个验证
- 为什么要显式配 `spring.cloud.nacos.discovery.ip: 127.0.0.1`（本机 7 个网卡，会选中 VMware 的 192.168.168.1）
- 日志位置：`logs/*.json`（根目录启动）vs `ticket-*/logs/*.json`（模块目录启动）

**预期输出：** 7 个 `status: UP`；Nacos 服务数 = 7。

- [x] **步骤 6：第 5 章 一次完整购票流程**

内容：
- 用 curl 走完：注册（可选）→ 登录 → 查影片 → 查场次 → 查座位图 → 下单 → 支付 → 查订单
- 每个请求的完整命令和响应片段
- 下单的黄金链路：网关 → order → movie（查价）→ 写订单 → seat（锁座）→ user（冻结余额）→ Kafka（ORDER_CREATED）→ notification
- 数据库观察点：order/order_item、seat.status/order_no、account.frozen_balance
- Redis 观察点：`seat:lock:<scheduleId>:<seatId>`

**预期输出：** 订单 `PENDING_PAYMENT` → 支付后 `PAID`；通知列表新增两条记录。

- [x] **步骤 7：第 6 章 网关与鉴权**

内容：
- 路由表（`/api/user/**`、`/api/movie/**`、…）
- JWT 校验流程：网关验签 → 注入 `X-User-Id` → 下游直接信任
- 公开路径白名单（注册、登录、影片、场次、座位图、告警 webhook）
- 演示：不带 token 访问 `/api/order/my` → 401
- 演示：伪造 `X-User-Id` 直接访问 8085 → 服务信任该头（说明网关是唯一入口的原因）
- 越权保护：`GET /api/order/<别人的单号>` → 403

**预期输出：** 401 / 403 的完整响应体。

- [x] **步骤 8：第 7 章 负载均衡与 OpenFeign**

内容：
- 起第二个 seat 实例：`java -jar ... --server.port=8084`
- Nacos 里同一服务出现两个实例
- 连续下单，观察日志里请求被分配到 8083 / 8084
- Feign 的声明式调用写法（`@FeignClient(name=...)`）
- 为什么用服务名而不是 IP：`lb://ticket-seat-service`
- 失败重试与超时的默认值（不配就是默认，别以为有）

**预期输出：** 两个实例的日志都有请求记录。

---

## 任务 3：手册第 8–11 章

- [x] **步骤 1：第 8 章 Sentinel**

内容：
- 三处接入：网关路由级限流、movie 热点参数、order Feign 熔断
- Nacos 三个 dataId 与完整 JSON（附录 C）
- 演示 1：Nacos 把 `movie-service` 阈值改成 5 → `ab -n 20 -c 5` → 出现 429
- 演示 2：热点参数 `scheduleDetail` 5 次/秒 → 第 6 次返回 BLOCKED
- 演示 3：停掉 seat 服务 → order 下单返回 fallback 文案
- **关键坑**：规则只能由 Nacos 下发；代码里再 loadRules 会覆盖
- 为什么用路由级规则而不是 API 分组（本版本组合下 API 分组不生效）

**预期输出：** 429 响应体、BLOCKED 日志、fallback 文案。

- [x] **步骤 2：第 9 章 Seata 分布式事务**

内容：
- AT 模式原理：分支注册 → undo_log 前后镜像 → 二阶段提交/回滚
- `@GlobalTransactional` 必须在 public 入口方法上（自调用会失效）
- `OrderWriter` 为什么要单独成 bean（本地事务边界）
- 混沌开关：`ticket.chaos.fail-after-seat-lock=true`
- 演练：
  1. 记录三个库的初始值（order 行数、seat 31/25 状态、account 余额）
  2. 打开开关，下单 → 500
  3. 再查：三方全部回到原值；`undo_log` 三张表行数最终为 0
- **边界**：Seata 管不到 Redis，座位占位会留到 TTL 到期
- 配置陷阱：file registry + grouplist 键必须是集群名

**预期输出：** 明确的「回滚前后」对照表。

- [x] **步骤 3：第 10 章 Kafka 可靠消息**

内容：
- 三个主题：`ticket.order.created` / `ticket.payment.succeeded` / `ticket.order.cancelled`
- 手动 ack（`manual_immediate`）+ `DefaultErrorHandler` + DLT
- 演练 1：发一条 `this-is-not-json` → 重试 2 次 → 进入 `.DLT` → 后续消息不受影响
- 演练 2：同一 `ticket.order.created` 发两次 → 通知只记一条（`notify:dedupe:*`）
- 延迟关单：`RDelayedQueue`（不是 PRO 的 `RReliableQueue`）
- 演示：把 `timeout-minutes` 临时改 1 → 下单 → 1 分钟后订单 CANCELLED，日志来自 `OrderTimeoutConsumer`
- 扫表兜底（每 30 秒）与延迟队列的分工

**预期输出：** DLT 主题存在且能消费出毒消息；通知日志只有一条。

- [x] **步骤 4：第 11 章 链路追踪**

内容：
- Micrometer Tracing + Brave + Zipkin（Sleuth 已被移除）
- HTTP / Feign / Kafka 三种传播
- 必配项：`sampling.probability=1.0`、两个 `observation-enabled`、`feign-micrometer`
- 演练：下单后从日志取 traceId → Zipkin 查 → 11 个 span / 6 个服务
- 日志里 `%X{traceId}` 的观察方式（GBK 控制台注意）

**预期输出：** 同一 traceId 出现在 Zipkin、order 日志、notification 日志。

---

## 任务 4：手册第 12–14 章 + 附录

- [x] **步骤 1：第 12 章 日志（ELK）**

内容：
- 链路：JSON 日志 → Filebeat → Kafka(`ticket.logs`) → Logstash → ES → Kibana
- 三个必踩的坑：Filebeat 路径、配置文件权限、Kafka listener
- Kibana 建 data view（UI + API 两种方式）
- 查询示例：按 `traceId`、按 `service.keyword`、按 `level.keyword`
- 索引命名 `ticket-logs-YYYY.MM.dd`

**预期输出：** Discover 里能看到日志；按 traceId 查到跨服务日志。

- [x] **步骤 2：第 13 章 指标与告警**

内容：
- `/actuator/prometheus` + 抓取配置（`host.docker.internal`）
- Grafana 自动供数（datasource + dashboard provisioning）
- 四个面板：QPS / P99 / 堆使用率 / 业务指标
- 告警规则 4 条；`ServiceDown` 的完整演练（停 seat → 2 分钟 → 三处出现 → 恢复 → resolved）
- `_created` 保留后缀的坑
- `jvm_memory_max_bytes = -1` 的坑

**预期输出：** Prometheus 11 个 target up；告警在 Prometheus/AlertManager/notification 三处可见。

- [x] **步骤 3：第 14 章 生产化清单、已知边界与排障**

内容分三块：

**A. 生产化清单**（来自计划 6 实施记录）
1. 弱口令与固定 token
2. `/api/alert/webhook` 完全公开
3. ES 关闭了安全认证
4. Filebeat `--strict.perms=false`
5. 端口只绑 127.0.0.1
6. ES/Logstash 堆大小
7. actuator 与业务同端口
8. 所有开关默认值（混沌、mock-success-rate）

**B. 已知边界（不是 bug，是设计取舍）**
- Seata 管不到 Redis
- Seata 2.5 不能用 Nacos 注册中心（客户端版本冲突）
- Sentinel API 分组在当前版本组合不生效
- Redisson 社区版没有可靠队列
- 扫表 + 延迟队列是双保险，不是冗余
- 延迟关单在 Redis 丢失时只能靠扫表

**C. 故障排查表**（至少 15 行）

格式：`症状 | 最可能的原因 | 排查命令 | 处置`

必须覆盖实施记录里的所有坑。

- [x] **步骤 4：附录 A 端口与地址速查**

表格：服务/中间件、宿主机地址、容器内地址、用途、默认账号。

- [x] **步骤 5：附录 B 常用命令**

按组件分组：
- Docker：`ps` / `logs` / `inspect` / `exec`
- MySQL：查订单/座位/余额/undo_log（带 `--default-character-set=utf8mb4`）
- Redis：座位锁 key、通知列表、去重 key、延迟队列 key
- Kafka：topics / describe / console-consumer / console-producer（注意 `MSYS_NO_PATHCONV=1`）
- ES：`_cat/indices` / `_count` / `_search`
- Nacos：规则导入 curl

- [x] **步骤 6：附录 C Nacos 配置与规则**

三个 dataId 的完整 JSON + 导入命令（`/nacos/v3/admin/cs/config`），并注明
group 是 `SENTINEL_GROUP`、type 是 `json`。

---

## 任务 5：实跑验证

- [x] **步骤 1：确认 Docker Desktop 已启动**

```bash
docker info >/dev/null && echo ok
```

- [x] **步骤 2：从零跑一遍快速开始**

```bash
cd /c/java/workspace/AICoding/ticket_cloud
./scripts/env-check.sh
./scripts/start-infra.sh --with-observability
./scripts/build.sh
./scripts/start-services.sh
./scripts/smoke-test.sh
./scripts/status.sh
./scripts/verify-observability.sh
```

要求：每一步的**实际输出**与手册里写的「预期输出」一致。
不一致就改手册（手册服从现实），或在实施记录里写明偏差原因。

- [x] **步骤 3：验证第 8/9/10/13 章的演练**

至少完整执行：
1. Sentinel 429（临时把阈值改 5）
2. Seata 回滚（混沌开关）
3. Kafka DLT
4. ServiceDown 告警闭环

每项确认后**恢复原配置**（阈值改回、开关关掉、服务重启）。

- [x] **步骤 4：停止并确认幂等**

```bash
./scripts/stop-services.sh
./scripts/stop-services.sh   # 第二次不应报错
./scripts/start-services.sh
./scripts/start-services.sh  # 第二次应显示「已在运行，跳过」
```

- [x] **步骤 5：更新计划状态并交付**

在本文档补「实施记录」，列出：
- 脚本与手册实际验证的结果
- 与计划不一致的地方
- 仍然没能自动化的步骤（比如必须点浏览器的部分）

---

## 实施记录（2026-10-19 执行）

### 实际产物

```
README.md
docs/演练手册.md            约 800 行，14 章 + 3 附录
scripts/                    10 个脚本
```

### 验证过程中发现并修正的 6 个问题

**1. Nacos v3 admin API 返回 403，不是「鉴权已关就能用」**

计划原本用 `/nacos/v3/admin/cs/config` 导入 Sentinel 规则。实测：

```
GET  /nacos/v3/admin/cs/config   -> 403 User not found
POST /nacos/v3/admin/cs/config   -> 403
GET  /nacos/v2/ns/instance/list  -> 410 Gone（提示改用 v3）
GET  /nacos/v1/cs/configs        -> 200 ✅
GET  /nacos/v1/ns/instance/list  -> 200 ✅
```

即使配了 `NACOS_AUTH_ENABLE=false`，v3 admin 仍然要求登录（控制台鉴权是独立的一套）。
**v1 的 open API 无需鉴权，可读可写。** 手册附录 C 与 `status.sh` 都已改用 v1，
参数名是 `group`（不是 `groupName`）。

**2. Windows 控制台按 GBK 发送中文，导致注册接口 500**

冒烟脚本最初传 `"nickname":"冒烟测试"`，服务端报：

```
JsonParseException: Invalid UTF-8 middle byte 0xcc
```

脚本里的中文字面量被按 GBK 字节发出。修复：脚本中的 JSON 一律用 ASCII
（`nickname: "smoke"`），手册第 1 章和排障表都补了这条。

**3. Python 在 Windows 上按 GBK 写 stdout，中文输出乱码**

`status.sh` 里 Python 打印的中文变成乱码。修复：所有脚本加
`export PYTHONIOENCODING=utf-8`。

**4. `start-services.sh` 的端口检测写反了**

原写法 `grep -q "LISTENING.*:$port "` 永远匹配不到 —— netstat 的输出顺序是
`地址 ... LISTENING PID`。后果是重复执行会再启动一轮 Java 进程（端口冲突后退出）。
修复为 `grep LISTENING | grep -q ":$port "`，并验证第二次执行输出：
`ticket-user-service 已在 8081 运行，跳过`。

**5. Seata 回滚后，同一批座位立刻下单会 409**

混沌演练用了座位 7/44，回滚后数据库 `status=0`，但 Redis 里的
`seat:lock:1:7` / `seat:lock:1:44` 还在（Seata 管不到 Redis，TTL 15 分钟）。
紧接着冒烟测试选中座位 7，返回 `409 座位已被占用`。

修复：
- 冒烟脚本改为「按顺序试前 5 个空位，直到锁成功」，并在输出里说明原因；
- 手册第 9.6 节和排障表补了这条。

**6. Prometheus 抓取有 15 秒延迟，验证脚本会误报**

服务刚重启时 `verify-observability.sh` 读到 6/7。改为最多重试 6 次（每次 5 秒）。

### 实测结果

| 验证项 | 结果 |
|---|---|
| `env-check.sh` | 通过（JDK 17.0.12 / Maven 3.9.9 / Docker 29.8.2） |
| `start-infra.sh --with-observability` | 17 个容器 Up，MySQL/Redis/ES healthy |
| `build.sh --skip-tests` | BUILD SUCCESS |
| `start-services.sh` | 7 个服务全部 OK；重复执行正确跳过 |
| `stop-services.sh` | 重复执行输出「没有运行中的微服务」 |
| `smoke-test.sh` | 注册 → 下单 → 支付 → PAID，耗时约 10 秒；正确跳过 2 个 Redis 占位座位后成功 |
| `status.sh` | 7 服务 UP、17 容器、Nacos 实例数 1、Prometheus 11/11、ES 文档数 > 0 |
| `verify-observability.sh` | 六项全部通过 |
| Sentinel 429 演练 | 改阈值为 5 → `200 200 200 200 200 429 429 429 429 429`，改回后恢复 |
| Seata 回滚演练 | 混沌开关打开后下单 500；订单数/座位/余额/undo_log 全部回到原值 |
| Kafka DLT | `this-is-not-json` 进入 `ticket.payment.succeeded.DLT` 并可消费 |
| 幂等消费 | 同一条消息发两次，通知记录 1 条，去重 key TTL ≈ 24h |
| 告警闭环 | 停 seat → ServiceDown firing → AlertManager active → notification `status=firing`；恢复后 `status=resolved` |
| 链路追踪 | 一次下单 11 个 span / 6 个服务，与手册一致 |

### 未执行的部分

- **`reset-data.sh` 只做了 `bash -n` 语法检查，没有实跑** —— 它会删除全部数据卷，
  属于破坏性操作，应由用户按需手动执行。
- **计划里的 `git commit` 步骤全部跳过**（按用户要求不自动提交）。

---

## 本计划的完成标志

- [x] `scripts/` 下 10 个脚本都能执行，`bash -n` 全部通过
- [x] `docs/演练手册.md` 14 章 + 3 附录齐全，每章都有命令和预期输出
- [x] `README.md` 的三条命令能跑通
- [x] 从「Docker 已启动」到「冒烟测试通过」不需要读源码
- [x] 四项核心演练（Sentinel 429 / Seata 回滚 / Kafka DLT / 告警闭环）能手复现
- [x] 手册里没有未经实测的「预期输出」
