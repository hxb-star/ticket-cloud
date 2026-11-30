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

### 后台管理

- 入口：`http://127.0.0.1:5173/admin`
- 种子账号：`alice / 123456`（超级管理员）
- 普通用户：`bob / 123456`（无后台权限）
- 角色：`SUPER_ADMIN`、`MOVIE_ADMIN`、`SCHEDULE_ADMIN`、`USER`
- 权限调整后需要重新登录，JWT 中的权限不会自动刷新。
- 已有数据卷必须先执行 `docker/init-sql/09-rbac.sql`：

```bash
docker exec tc-mysql mysql -uroot -p"$(grep '^MYSQL_ROOT_PASSWORD=' docker/.env | cut -d= -f2)" \
  < docker/init-sql/09-rbac.sql
```

## 微信支付（Native 扫码）

- 默认 `ticket.wechatpay.mode=mock`：支付服务内嵌模拟微信网关，
  页面展示真实二维码格式，点击“模拟扫码支付”会生成带签名和 AES-GCM 加密的回调，
  完整走一遍验签 → 解密 → 改单 → Kafka 事件。
- mock 密钥首次启动自动生成在 `logs/mock-wechatpay/`（宿主模式相对项目根目录；
  容器模式映射到 `ticket-payment-service/logs/mock-wechatpay/`），重启复用；
  这些文件只用于本地，不要提交。
- 切换真实微信：
  1. 准备商户号、AppID、APIv3 密钥、商户私钥、微信平台公钥。
  2. 设置 `ticket.wechatpay.mode=real`，配置
     `merchant-private-key-path`、`platform-public-key-path`、
     `merchant-serial-number`、`app-id`、`mch-id`。
  3. `notify-url` 必须是微信可访问的公网 HTTPS 地址。
  4. 调整 `base-url` 为 `https://api.mch.weixin.qq.com`（默认值）。
- 主动查单每 30 秒扫描超过 30 秒未支付的流水；订单取消事件会触发微信关单。
- 自动退款：微信已收款但订单已取消/不存在时（典型是超时关单后支付回调迟到），
  order-service 调用 payment-service 发起全额退款，订单状态 `CANCELLED → REFUNDED`。
  退款以 `out_refund_no`（由支付单号派生）做幂等；真实微信同步返回 `PROCESSING` 时，
  由对账任务主动查退款单收尾，不依赖退款回调。
- 已有库升级需要手动执行 `docker/init-sql/10-wechat-refund-migration.sql`。

## Arthas 排查（容器模式）

服务镜像基于 `eclipse-temurin:17-jre-jammy`，**JRE 不带 `jps` / `jcmd`**，
直接 `java -jar arthas-boot.jar` 会报错：

```
[ERROR] Cannot find java process. Try to run `jps` or `jcmd` commands ...
```

容器的 entrypoint 是 `java -jar /app/app.jar`，业务进程就是 **PID 1**，直接指定 PID 即可：

```bash
# 宿主机：把 boot jar 拷进容器（已有则跳过）
docker cp arthas-boot.jar tc-order-service:/tmp/

# 容器内
docker exec -it tc-order-service sh
cat /proc/1/cmdline | tr '\0' ' '; echo                 # 确认是 java -jar /app/app.jar
java -jar /tmp/arthas-boot.jar 1
```

### JRE 缺少 attach 模块（AgentLoadException）

如果启动时再报 `NoClassDefFoundError: com/sun/tools/attach/AgentLoadException`
（或 `.../com/sun/tools/attach/VirtualMachine`），说明执行 attach 的 JRE 没有
attach 模块。两种处理方式：

**方式一：容器内临时安装 JDK（不改镜像，适合查一次）**

```bash
apt-get update && apt-get install -y --no-install-recommends openjdk-17-jdk-headless

export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export PATH="$JAVA_HOME/bin:$PATH"
java -version                                   # 确认是 JDK 17
java -jar /tmp/arthas-boot.jar 1                # 用离线包时改为 /tmp/arthas-bin/arthas-boot.jar
```

> 必须同时改 `JAVA_HOME`：`arthas-boot` 会用 `JAVA_HOME` 下的 `java` 启动 attach
> 子进程，只换启动命令仍可能继续用 `/opt/java/openjdk` 的 JRE。
> 容器重建后该安装会丢失。
> 如果容器装不了包（apt 无网络），从宿主机 JDK 镜像里拷一份进去：
```bash
# 宿主机
docker create --name arthas-jdk eclipse-temurin:17-jdk-jammy
docker cp arthas-jdk:/opt/java/openjdk ./jdk17
docker rm arthas-jdk
docker cp ./jdk17 tc-order-service:/opt/jdk17

# 容器内
export JAVA_HOME=/opt/jdk17
export PATH="$JAVA_HOME/bin:$PATH"
java -jar /tmp/arthas-bin/arthas-boot.jar 1
```

**方式二：只给单个服务构建 JDK 调试镜像（适合反复排查）**

`docker/service.Dockerfile` 的 base image 已抽成 build arg，默认仍是 JRE：

```dockerfile
ARG BASE_IMAGE=eclipse-temurin:17-jre-jammy
FROM ${BASE_IMAGE}
```

只重建目标服务，其他 6 个服务不受影响：

```bash
docker build -f docker/service.Dockerfile \
  --build-arg BASE_IMAGE=eclipse-temurin:17-jdk-jammy \
  -t ticket-cloud/ticket-order-service:1.0.0-SNAPSHOT \
  ticket-order-service

docker compose -f docker/docker-compose.yml up -d --no-deps --force-recreate ticket-order-service

# 容器重建后 /tmp 是空的，重新拷贝；无外网时连带拷 arthas-bin（见上文离线包）
docker cp arthas-boot.jar tc-order-service:/tmp/

# 容器内：JDK 镜像自带 jps / attach
docker exec -it tc-order-service sh
java -jar /tmp/arthas-boot.jar 1
```

> JDK 镜像比 JRE 大约 200MB，仅用于本地排查；正式构建仍走默认 JRE。
> 需要排查其他服务时，把 `-t` 和最后的构建上下文换成对应服务目录即可。

容器无外网时，`arthas-boot` 无法从 Maven 中央仓库下载运行时，改用离线包
（版本与 boot 保持一致，`4.3.5` 可替换）：

```bash
# 宿主机下载并解压（JRE 镜像里没有 unzip，必须在宿主机解压）
curl -L -o arthas-bin.zip https://maven.aliyun.com/repository/public/com/taobao/arthas/arthas-bin/4.3.5/arthas-bin-4.3.5.zip
unzip arthas-bin.zip
docker cp arthas-bin tc-order-service:/tmp/
docker exec -it tc-order-service sh -c 'java -jar /tmp/arthas-bin/arthas-boot.jar 1'
```

> 备用下载地址：GitHub Releases 的 `arthas-all-4.3.5/arthas-bin.zip`，
> 或 Maven Central 的 `com/taobao/arthas/arthas-bin/4.3.5/arthas-bin-4.3.5.zip`。

### 常用 CPU 排查命令

进入 Arthas 后按“先看整体 → 定位线程 → 火焰图 → 方法级验证”的顺序排查：

```bash
# 1. 整体总览：CPU 使用率、线程数、GC、堆和 TOP 线程，Ctrl+C 退出
dashboard

# 2. 找出 CPU 占用最高的 5 个线程及其栈
thread -n 5
thread -n 5 -i 5000        # 每 5 秒采样一次，连续观察抖动

# 3. 查看指定线程的完整调用栈（线程 ID 来自上一步）
thread 32

# 4. 找阻塞源和阻塞线程
thread -b                 # 当前阻塞其他线程的“元凶”
thread --state BLOCKED    # 所有 BLOCKED 线程

# 5. CPU 火焰图（async-profiler）
profiler list             # 支持的采样事件：cpu / alloc / lock / wall
profiler start            # 默认 cpu 事件、10ms 采样
profiler start -d 30      # 采 30 秒后自动停止
profiler status
profiler stop --format html   # 生成 profile.html 火焰图（默认落在当前工作目录，即 /app）
docker cp tc-order-service:/app/profile.html .   # 宿主机执行，把火焰图拷出来
```

定位到可疑方法后，再做方法级验证（以订单服务为例）：

```bash
# 方法调用统计：每 10 秒输出一次调用次数、RT、失败率
monitor -c 10 com.ticketcloud.order.controller.OrderController createOrder

# 追踪调用链路耗时，只打印耗时超过 200ms 的调用
trace com.ticketcloud.order.controller.OrderController createOrder '#cost > 200' -n 5

# 观察慢请求的入参、返回值和异常
watch com.ticketcloud.order.controller.OrderController createOrder \
  '{params, returnObj, throwExp}' '#cost > 200' -x 2
```

> `JAVA_TOOL_OPTIONS` 会被 Arthas 自身继承，启动时出现 `Picked up JAVA_TOOL_OPTIONS`
> 属正常现象，不影响 attach。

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
