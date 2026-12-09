# 压测（loadtest）

用 [k6](https://k6.io/) 对这个项目做负载测试。脚本里的注释比代码多，不熟悉 k6 也能改。

## 0. 快速开始

```bash
# 1) 起环境（任选其一）
./scripts/docker-up.sh                    # 容器模式
# 或 ./scripts/start-infra.sh && ./scripts/start-services.sh   # 宿主模式

# 2) 体检，看看 k6 / 网关 / 容器 / 座位数量 / 当前限流规则
bash loadtest/prepare.sh

# 3) 临时放开 Sentinel（会先备份到 loadtest/.backup/）
bash loadtest/prepare.sh --raise-sentinel

# 4) 扩容数据（可选，但建议。新增 20 个场次 / 960 个座位）
source docker/.env
docker exec -i tc-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" < loadtest/seed-loadtest.sql

# 5) 压测
k6 run loadtest/read.js
k6 run -e VUS=50 -e USERS=100 loadtest/order-flow.js
k6 run -e VUS=20 -e USERS=20  loadtest/pay-flow.js

# 6) 恢复限流
bash loadtest/prepare.sh --restore-sentinel
```

> Windows 用 Git Bash 执行 `bash loadtest/prepare.sh`，不要直接双击或 `.\prepare.sh`。
>
> `pay-flow.js` 需要服务端处于微信 mock 模式（默认 `ticket.wechatpay.mode=mock`）；
> real 模式要真人扫码，脚本无法自动完成支付。

## 1. 为什么用 k6

- 单二进制，Windows 直接装，不需要 JVM/GUI
- 脚本是 JS，能编排出「登录拿 token → 下单 → 取消」这种有状态链路
- 内置阈值（thresholds），p95 超标时退出码非 0，可以进 CI
- 比 JMeter 轻，脚本可读、可 diff

安装：

```powershell
winget install k6.k6
# 或 choco install k6
# 或 scoop install k6
```

## 2. 三个脚本分别测什么

| 脚本 | 链路 | 特点 |
|---|---|---|
| `read.js` | 影片列表 / 场次列表 / 场次详情 / 座位图 | 纯读，可持续，用来找读链路瓶颈 |
| `order-flow.js` | 下单 → 取消 → 下一轮 | **可持续写压测**。取消会释放座位，可以一直循环 |
| `pay-flow.js` | 下单 → 预支付 → 模拟微信回调 → 轮询到 COMPLETED → 校验出票 | **一次性**。座位永久售出，只适用于 `ticket.wechatpay.mode=mock` |

写链路完整依赖：网关 JWT → Seata 全局事务 → movie 查价 → seat 锁座（Redis + MySQL）
→ Kafka → RocketMQ 延迟关单。支付另走微信 Native 流程：`POST /api/payment/prepay`
拿 `paymentNo` → 微信回调（mock 模式下用 `POST /api/payment/mock/{paymentNo}/pay` 模拟）
→ Kafka `ticket.payment.succeeded` → 订单 `COMPLETED` + 出票。账户余额不参与订单链路。

## 3. 参数

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `BASE` | `http://127.0.0.1:8080` | 入口地址，默认走网关 |
| `TARGET_VUS` | `50` | `read.js` 的目标并发 |
| `VUS` | `50` / `20` | 写压测的并发 VU 数 |
| `USERS` | `100` / `20` | 预注册用户数，**必须 >= VUS** |
| `DURATION` | `2m` | `order-flow.js` 持续时间 |
| `RUN_ID` | `default` | 用户池标识，重复运行会复用同一批 `lt<RUN_ID>_<n>` 用户 |
| `PASSWORD` | `123456` | 压测用户密码 |

示例：

```bash
k6 run -e TARGET_VUS=100 loadtest/read.js
k6 run -e VUS=100 -e USERS=200 -e DURATION=5m loadtest/order-flow.js
```

## 4. 压测前必须知道的 7 个坑

### 4.1 Sentinel 会先拦住你

默认规则（Nacos）：

| dataId | 规则 |
|---|---|
| `sentinel-gateway-flow-rules` | 网关 api-order 50 QPS、api-public 200 QPS |
| `sentinel-movie-hot-rules` | 同一个 `scheduleId` 5 QPS（**下单时 order 也会调这个接口**） |
| `sentinel-order-degrade-rules` | order → seat 熔断 |

不放开的话，压测很快被限流，测到的是 Sentinel 不是服务。
`prepare.sh --raise-sentinel` 会把这三份规则临时置为 `[]`，压测后 `--restore-sentinel` 还原。

### 4.2 业务失败也是 HTTP 200

`GlobalExceptionHandler` 把业务异常包成 `HTTP 200 + body.code != 200`。
所以脚本除了 `http_req_failed` 还统计了 `business_ok`，**看结果一定要看 `business_ok`**。
网关自己触发的限流是 HTTP 429，会计入 `http_req_failed`。

### 4.3 座位和订单的状态是有上限的

- 原始数据只有 **8 个场次 × 48 座 = 384 个座位**
- 每个用户最多 **1 个未支付订单**（`max-pending-per-user: 1`）
- 座位占位 TTL **15 分钟**
- 支付走微信 mock（`ticket.wechatpay.mode=mock`），不需要账户余额；`pay-flow.js` 会把座位永久售出

所以写压测用「下单 → 取消」闭环；要更高并发先跑 `seed-loadtest.sql` 扩容。

### 4.4 用户注册很慢

注册走 BCrypt（rounds=10），单次几十到一百多毫秒。
脚本在 `setup()` 里一次性注册 `USERS` 个用户，之后复用。`setupTimeout` 已调到 10 分钟。
`RUN_ID` 固定时重复运行会复用用户，不会无限堆数据。

### 4.5 每个服务容器只有 512m 内存

`docker/docker-compose.yml` 里 `mem_limit: 512m`。
order-service 的 Seata + Feign 链路最容易先撞内存/GC 上限，这是预期瓶颈之一。

### 4.6 链路追踪默认 100% 采样

所有服务 `spring.tracing.sampling.probability: 1.0`。
高并发下 Zipkin 上报会明显拖慢服务。认真压测时建议改成 `0.1` 后重启服务
（改 `application.yml` 或用环境变量 `SPRING_TRACING_SAMPLING_PROBABILITY=0.1`）。
也可以用 `prepare.sh --stop-collectors` 临时停掉 Filebeat/Logstash/Zipkin，
但注意 Zipkin 停掉后服务端导出会报错，反而增加少量开销。

### 4.7 压测机不要和被压环境同机

容器模式下 7 个服务 + 19 个中间件都在本机，再加 k6 会互相抢 CPU。
条件允许时在另一台机器上运行 k6，`-e BASE=http://<被测机>:8080`。

## 5. 结果怎么看

k6 结束会打印一张汇总表。重点：

| 指标 | 含义 | 建议关注 |
|---|---|---|
| `http_req_duration` | 请求耗时 | p(95)、p(99) |
| `business_ok` | body.code === 200 的比例 | 低于 0.98 先查原因 |
| `http_req_failed` | HTTP 层失败 | 429 说明被网关限流 |
| `orders_created` | `order-flow.js` 下单成功次数 | 除以测试时长就是写 QPS |
| `orders_completed` | `pay-flow.js` 订单最终 COMPLETED 的次数 | 一次性场景下应等于 VUS |
| `tickets_issued` | 出票张数 | 每个座位应出 1 张，和座位数一致 |
| `pay_settle_ms` | 模拟支付成功 → 订单 COMPLETED 的延迟 | 反映 Kafka 消费 + 出票能力 |
| `order_failures{reason}` / `pay_flow_failures{step,reason}` | 失败分类 | 快速定位是座位、限流还是出票 |

配合项目已有的观测栈：

- Grafana：http://127.0.0.1:3000（看 `http_server_requests_seconds`、JVM、Hikari）
- Prometheus：http://127.0.0.1:9090
- Zipkin：http://127.0.0.1:9411（采样调整后）
- 容器资源：`docker stats`

常见失败原因：

| 现象 | 原因 |
|---|---|
| `sentinel_rate_limited` | Sentinel 没放开 |
| `seat_occupied` / `座位已被占用` | 座位被别的 VU 占用，或 Redis 里有幽灵占位（TTL 15 分钟） |
| `pending_order_limit` | 上一轮取消失败，用户仍有未支付订单 |
| `user_lock_contention` | USERS < VUS，多个 VU 共用同一个用户 |
| 大量 429 | 网关流控规则生效中 |

## 6. 压测后清理

```bash
# 恢复 Sentinel
bash loadtest/prepare.sh --restore-sentinel

# 恢复采集容器（如果用了 --stop-collectors）
docker start tc-zipkin tc-logstash tc-filebeat
```

`pay-flow.js` 跑完后座位是已售状态、订单是 COMPLETED 且已出票，想重复跑：

```bash
# ⚠ 破坏性：会删除压测用户的订单/电子票/支付/流水，并把所有座位复位
source docker/.env
docker exec -i tc-mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" < loadtest/reset-loadtest-data.sql

# 清掉 Redis 座位占位键（SQL 清不掉）
docker exec tc-redis sh -c \
  "redis-cli --scan --pattern 'seat:occupy:*' | xargs -r redis-cli DEL"
```

想彻底清空环境，用项目自带脚本（需输入 `YES`）：`bash scripts/reset-data.sh`。

## 7. 建议的压测顺序

1. **只读基线**：`read.js`，10 → 50 → 100 VU，记录 p95/p99 和 QPS
2. **写链路**：`order-flow.js`，10 → 50 → 100 VU，找到 order-service 饱和点
3. **混合**：读 8 : 写 2，同时跑两个 k6 实例
4. **全链路正确性**：`pay-flow.js` 跑一轮，确认订单最终都是 `COMPLETED`，且每个座位都出了票
5. **稳定性**：目标 VU 跑 30–60 分钟，观察内存、连接池、Kafka lag 是否随时间恶化

预期瓶颈排序：**order-service（Seata + 3 次 Feign）→ MySQL 连接池（默认 10）→ seat-service 的 Redis/MySQL 每次锁座 → 网关**。
