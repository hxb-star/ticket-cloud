# ticket_cloud

一个用于学习的生产级 Spring Cloud 微服务项目：在线选座购票。
7 个服务 + 19 个中间件容器，覆盖注册发现、网关、限流熔断、分布式事务、
可靠消息（Kafka 事件总线 + RocketMQ 定时消息）、链路追踪和可观测性。

> **不是生产系统。** 口令、端口、安全开关都是本机演练用的，生产化清单见手册第 14 章。

## 快速开始

前提：JDK 17+、Maven 3.9+、Docker Desktop 已启动，内存可用 8GB 以上。

```bash
./scripts/env-check.sh
./scripts/start-infra.sh --with-observability
./scripts/build.sh --skip-tests
./scripts/start-services.sh
./scripts/smoke-test.sh
```

> **PowerShell 用户注意**：`scripts/` 下都是 bash 脚本。在 PowerShell 里直接
> `.\scripts\start-services.sh` 不会执行，只会用关联程序打开文件——请改用
> `bash .\scripts\start-services.sh`，或者直接在 Git Bash 里运行 `./scripts/start-services.sh`。
> 停止服务同理：`bash .\scripts\stop-services.sh`。

### 容器化运行（7 个微服务）

前置：JDK 17、Maven 3.9、Docker Desktop 已启动。

```bash
./scripts/build-images.sh      # 宿主 mvn package + 构建 7 个镜像
./scripts/docker-up.sh         # 启动中间件 + 7 个服务并等待健康
./scripts/docker-down.sh       # 停止服务容器（中间件和数据卷保留）
bash scripts/status.sh         # 容器模式下自动读容器健康状态
```

- 只发布网关到 `127.0.0.1:8080`，其余服务只在 compose 网络内。
- 进入容器排查：`docker exec -it tc-user-service sh`
- 查看容器日志：`docker logs --tail 100 tc-order-service`
- 宿主模式（`./scripts/start-services.sh`）仍然可用，两种模式不要同时运行。
- **宿主模式前置**：`docker/rocketmq/broker.conf` 的 `brokerIP1` 现在是 `rocketmq`，
  所以切回宿主模式跑 order-service 前，`C:\Windows\System32\drivers\etc\hosts`
  必须有 `127.0.0.1 rocketmq`。`scripts/start-services.sh` 已内置预检，缺失时会提示并退出。
- **Prometheus 已切到容器模式**：`docker/prometheus/prometheus.yml` 用
  `ticket-<svc>:<port>` 抓取。若切回宿主模式并要观测指标，需要把 target 改回
  `host.docker.internal:808x`（或另建一份配置）。
- **冒烟脚本已知缺口**：容器模式下 `scripts/smoke-test.sh` 第 8 步从宿主机 `logs/`
  取 traceId 会取不到，但冒烟本身仍判定通过；链路是否正常以 Zipkin 为准。
- `scripts/verify-observability.sh` 第 1 节按容器健康判定，切回宿主模式后需要改回
  端口探测（或直接看第 2 节的 Prometheus targets）。

全部通过后：

| 入口 | 地址 |
|---|---|
| 购票前端 | http://127.0.0.1:5173 |
| 网关 | http://127.0.0.1:8080 |
| Nacos | http://127.0.0.1:8849 |
| Zipkin | http://127.0.0.1:9411 |
| Kibana | http://127.0.0.1:5601 |
| Grafana | http://127.0.0.1:3000（admin / admin） |
| Prometheus | http://127.0.0.1:9090 |

种子用户：`alice` / `bob`，密码 `123456`。

### 启动购票前端

后端起来之后：

```bash
cd frontend
npm install
npm run dev        # http://127.0.0.1:5173
```

前端通过 Vite 代理请求网关（后端没有 CORS 配置），详见 [frontend/README.md](frontend/README.md)。

## 文档

- **[演练手册](docs/演练手册.md)** —— 16 章，每章都有命令、预期输出和原理说明
- [设计规格](docs/superpowers/specs/2026-10-14-ticket-cloud-design.md)
- [RocketMQ 死信队列处理方案](docs/superpowers/specs/2026-10-23-rocketmq-dlq-handling.md)
- 实现计划：[1 基础设施](docs/superpowers/plans/2026-10-14-plan-1-infrastructure.md) /
  [2 领域服务](docs/superpowers/plans/2026-10-14-plan-2-domain-services.md) /
  [3 编排](docs/superpowers/plans/2026-10-14-plan-3-orchestration.md) /
  [4 事务与流控](docs/superpowers/plans/2026-10-14-plan-4-transactions-and-flow.md) /
  [5 追踪与消息](docs/superpowers/plans/2026-10-14-plan-5-tracing-and-kafka.md) /
  [6 可观测栈](docs/superpowers/plans/2026-10-14-plan-6-observability-stack.md) /
  [7 手册与脚本](docs/superpowers/plans/2026-10-14-plan-7-drill-handbook.md) /
  [8 RocketMQ 超时关单](docs/superpowers/plans/2026-10-23-plan-8-rocketmq-delay-close.md)

## 技术栈

Spring Boot 3.5 / Spring Cloud 2025.0 / Spring Cloud Alibaba 2025.0 /
Nacos / Gateway / OpenFeign / LoadBalancer / Sentinel / Seata /
Kafka（业务事件总线）/ RocketMQ 5.x（订单超时定时消息）/ Redisson /
Micrometer Tracing + Zipkin /
Prometheus + Grafana + AlertManager / Elasticsearch + Logstash + Kibana + Filebeat

## 目录

```
ticket_cloud/
├── ticket-common/              公共模块
├── ticket-gateway/             8080  网关
├── ticket-user-service/        8081  用户与账户
├── ticket-movie-service/       8082  影片与场次
├── ticket-seat-service/        8083  座位
├── ticket-order-service/       8085  订单
├── ticket-payment-service/     8086  支付
├── ticket-notification-service/ 8087 通知与告警
├── frontend/                   用户购票端（Vue 3 + Vite + Element Plus）
├── docker/                     compose 与中间件配置
├── scripts/                    运维脚本
└── docs/                       设计、计划、演练手册
```

## 脚本

| 脚本 | 作用 |
|---|---|
| `env-check.sh` | 环境与端口检查 |
| `build.sh [--skip-tests]` | 构建 |
| `start-infra.sh [--with-observability]` | 启动中间件 |
| `stop-infra.sh` | 停止中间件（保留数据） |
| `start-services.sh` | 启动 7 个服务并等待健康（宿主模式） |
| `stop-services.sh` | 按端口停止服务（宿主模式） |
| `build-images.sh` | 构建 7 个服务镜像 |
| `docker-up.sh` | 启动中间件 + 7 个服务容器并等待健康 |
| `docker-down.sh` | 停止服务容器（保留中间件与数据卷） |
| `status.sh` | 一屏看全局 |
| `smoke-test.sh` | 端到端购票冒烟 |
| `dlq.sh` | RocketMQ 死信：check / list / show / replay / export |
| `kafka-dlq.sh` | Kafka 死信：check / list / show / replay / export |
| `verify-observability.sh` | 观测栈验证 |
| `reset-data.sh` | ⚠ 清空所有数据卷（需输入 YES） |
