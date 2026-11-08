# ticket_cloud 微服务容器化设计

> 状态：待评审
> 日期：2026-11-08
> 范围：7 个 Spring Boot 微服务进 Docker。中间件编排沿用现有 `docker/docker-compose.yml`。

## 1. 结论

- 可行。7 个服务**必须一起容器化**，不能只放一部分，也不能与宿主机上的服务混跑。
- 镜像采用**宿主机构建 + 轻量镜像**：沿用 `scripts/build.sh` 产出 JAR，Dockerfile 只把 JAR COPY 进 JRE 镜像。
- **只发布网关 8080** 到宿主机，其余 6 个服务的端口不出容器网络。
- 前端、CI/CD、生产化加固不在本次范围。
- 宿主模式（`scripts/start-services.sh`）保留可用，容器模式通过 compose profile 切换。

## 2. 目标与非目标

### 目标

1. `docker compose --profile app up -d` 一条命令拉起中间件 + 7 个服务。
2. 容器模式下的注册发现、配置中心、链路追踪、指标、日志行为与宿主模式一致。
3. 现有中间件 compose、初始化 SQL、数据卷不变。
4. 现有冒烟测试与前端开发流程不受影响。

### 非目标

- 前端容器化（Vite dev server 继续跑在宿主机）。
- CI/CD 流水线与镜像仓库推送。
- 生产环境加固：TLS、鉴权、精细化资源配额、多节点部署。
- 将中间件改为外部托管。

## 3. 现状与约束

| 项 | 现状 | 容器化后的影响 |
|---|---|---|
| 服务启动 | `scripts/start-services.sh` 在宿主机 `java -jar` | 改为 compose 容器 |
| 基础设施 | 已全部在 `docker/docker-compose.yml` | 基本不改 |
| 服务地址 | 7 份 `application.yml` 硬编码 `127.0.0.1` | 容器内 `127.0.0.1` 指向自己，必须覆盖 |
| Nacos 注册 IP | 显式 `spring.cloud.nacos.discovery.ip: 127.0.0.1` | 必须留空，自动取容器 eth0 |
| Nacos 配置导入 | seat / order / payment 用 `spring.config.import` | import 在 profile 文件之前解析，需显式传地址 |
| Kafka | compose 已预留 `INTERNAL` listener，广播 `kafka:9094` | 直接可用 |
| RocketMQ | Broker 与 Proxy 同容器，Proxy gRPC 监听 18081 | 服务端配置改 `rocketmq:18081` |
| Seata | 服务端注册到 Nacos，客户端用 file registry + grouplist | grouplist 改 `seata:8091` |
| 日志 | logback 写相对路径 `logs/`，Filebeat 扫宿主机项目目录 | 需把宿主机日志目录挂回容器 |
| 监控 | Prometheus 抓 `host.docker.internal:808x` | 只发布网关后必须改为容器服务名 |
| 状态/验证脚本 | 直接 curl 8081–8087 | 需改为容器健康状态或 Prometheus API |

### 为什么必须 7 个一起进容器

服务在 Nacos 注册的是容器 IP（172.x）。如果把网关留在宿主机、其余服务放进容器，宿主机上的网关拿到 172.x 地址后无法直连 Docker Desktop 的容器网络，路由会全部失败。反过来把网关放容器、服务留宿主机也一样：容器里的 `127.0.0.1` 不是宿主机。

Docker Desktop 在 Windows 上不支持 `network_mode: host`，所以没有混跑的低成本方案。

## 4. 方案选择

| 方案 | 做法 | 优点 | 缺点 | 结论 |
|---|---|---|---|---|
| A | 宿主机 `mvn package`，Dockerfile 只 COPY JAR | 构建快，与现有脚本贴合 | 镜像构建依赖宿主工具链 | **采用** |
| B | 容器内多阶段构建（Maven → JRE） | 构建环境自包含、可复现 | 首次构建下载全部依赖，慢 | 备选，本次不采用 |
| C | Jib / Buildpacks | 不用 Dockerfile，增量快 | 改 pom，构建过程不透明 | 不采用 |

选择 A 的理由：项目本身已要求 JDK 17 + Maven 3.9，`scripts/build.sh` 是既有入口；镜像构建只做 COPY，单镜像几秒完成，调试和迭代成本最低。后续接 CI 时，A 的形态（CI 里先 `mvn verify` 再构建镜像）同样通用。

## 5. 设计

### 5.1 镜像构建

构建分两步：宿主 Maven 打包，Docker 只负责把 JAR 放进运行镜像。

新增 `docker/service.Dockerfile`，7 个服务共用：

```dockerfile
FROM eclipse-temurin:17-jre-jammy

RUN apt-get update && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/*

WORKDIR /app

# 构建上下文是各模块目录；可执行 jar 由宿主 Maven 生成
COPY target/*.jar /app/app.jar

ENV TZ=Asia/Shanghai \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError"

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

新增 `scripts/build-images.sh`：

```bash
#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# 与 compose 共用同一份 tag；.env 不会自动进入 bash
if [ -f docker/.env ]; then
  set -a
  # shellcheck disable=SC1091
  . ./docker/.env
  set +a
fi
TAG="${TICKET_IMAGE_TAG:-1.0.0-SNAPSHOT}"

# 1. 宿主打包（复用现有脚本，内部会先停止宿主模式的服务）
"$ROOT/scripts/build.sh" --skip-tests

# 2. 逐模块构建镜像，context 是该模块目录
SERVICES=(
  ticket-gateway
  ticket-user-service
  ticket-movie-service
  ticket-seat-service
  ticket-order-service
  ticket-payment-service
  ticket-notification-service
)
for svc in "${SERVICES[@]}"; do
  docker build -f docker/service.Dockerfile \
    -t "ticket-cloud/${svc}:${TAG}" "$svc"
done
```

约定：

- 构建上下文是模块目录，`COPY target/*.jar` 依赖 `mvn package` 已产出可执行 jar。
- `TICKET_IMAGE_TAG` 从 `docker/.env` 读取，脚本内提供默认值。
- 每次构建镜像前都会重新打包，不存在镜像里带旧 jar 的问题。
- 不需要根目录 `.dockerignore`：上下文只有单个模块，`target/` 中除 jar 外的内容也会传输，但单个模块几十 MB 量级，本地构建可接受。若后续觉得慢，可在各模块加 `.dockerignore` 只保留 `target/*.jar`。
- 宿主需要 JDK 17 + Maven 3.9，项目原本就依赖这两个条件；`scripts/env-check.sh` 已做检查。

单个服务手工构建：

```bash
docker build -f docker/service.Dockerfile \
  -t ticket-cloud/ticket-gateway:1.0.0-SNAPSHOT \
  ticket-gateway
```

镜像命名：`ticket-cloud/<service>:<TICKET_IMAGE_TAG>`，tag 默认 `1.0.0-SNAPSHOT`。

### 5.2 容器内配置

每个服务新增 `src/main/resources/application-docker.yml`，只写与宿主模式不同的项。通过 compose 注入 `SPRING_PROFILES_ACTIVE=docker` 激活。

通用映射：

| 配置项 | 宿主值 | 容器值 |
|---|---|---|
| MySQL | `127.0.0.1:3307` | `mysql:3306` |
| Redis | `127.0.0.1:6379` | `redis:6379` |
| Nacos discovery / config | `127.0.0.1:8848` | `nacos:8848` |
| Nacos 注册 IP | `127.0.0.1` | `""`（自动取容器 IP） |
| Sentinel Dashboard | `127.0.0.1:8858` | `sentinel-dashboard:8858` |
| Zipkin | `127.0.0.1:9411` | `zipkin:9411` |
| Kafka | `127.0.0.1:9092` | `kafka:9094` |
| RocketMQ Proxy | `127.0.0.1:18081` | `rocketmq:18081` |
| Seata grouplist | `127.0.0.1:8091` | `seata:8091` |

各服务实际需要覆盖的项：

| 服务 | MySQL | Redis | Kafka | RocketMQ | Seata | Sentinel | Nacos 配置 |
|---|---|---|---|---|---|---|---|
| ticket-gateway | - | - | - | - | - | ✓ | - |
| ticket-user-service | ✓ | - | - | - | ✓ | - | - |
| ticket-movie-service | ✓ | - | - | - | - | ✓ | - |
| ticket-seat-service | ✓ | ✓ | - | - | ✓ | - | ✓ |
| ticket-order-service | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| ticket-payment-service | ✓ | - | ✓ | - | - | - | ✓ |
| ticket-notification-service | - | ✓ | ✓ | - | - | - | - |
| 公共项 | - | - | - | - | - | - | Nacos + Zipkin + 注册 IP |

`application-docker.yml` 示例（order-service）：

```yaml
spring:
  cloud:
    nacos:
      config:
        server-addr: nacos:8848
      discovery:
        server-addr: nacos:8848
        ip: ""
    sentinel:
      transport:
        dashboard: sentinel-dashboard:8858
      datasource:
        degrade:
          nacos:
            server-addr: nacos:8848
  datasource:
    url: jdbc:mysql://mysql:3306/ticket_order?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false
  data:
    redis:
      host: redis
  kafka:
    bootstrap-servers: kafka:9094

management:
  zipkin:
    tracing:
      endpoint: http://zipkin:9411/api/v2/spans

ticket:
  rocketmq:
    endpoints: rocketmq:18081

seata:
  service:
    grouplist:
      default: seata:8091
```

#### Nacos 配置导入的顺序问题

seat / order / payment 三个服务在 `application.yml` 中使用：

```yaml
spring:
  config:
    import:
      - optional:nacos:ticket-order-service.yaml?group=TICKET_GROUP&refreshEnabled=true
```

`spring.config.import` 在 profile 文件加载**之前**解析。只把 `spring.cloud.nacos.config.server-addr` 写进 `application-docker.yml`，import 阶段仍会使用基础配置里的 `127.0.0.1:8848`。

实测 Spring Cloud Alibaba 2025.0.0.0 的 `NacosConfigDataLocationResolver` 只读取 query 里的 `group` / `refreshEnabled` / `preference`，**不读取 `serverAddr`**，因此 import URL 本身不需要修改。正确做法是在 compose 中注入环境变量：

```yaml
x-app-env: &app-env
  SPRING_PROFILES_ACTIVE: docker
  # import 在 profile 文件之前解析；环境变量在该阶段已经可见
  SPRING_CLOUD_NACOS_CONFIG_SERVER_ADDR: nacos:8848
```

环境变量优先级高于 `application.yml`，且在整个配置解析阶段都可见。宿主机模式不设置该变量，回落到各服务 `application.yml` 里的 `spring.cloud.nacos.config.server-addr: 127.0.0.1:8848`，行为不变。

#### Nacos 注册 IP

容器内只有一个 eth0，不存在宿主机"7 个网卡挑中 VMware 虚拟网卡"的问题。`application-docker.yml` 把 `spring.cloud.nacos.discovery.ip` 设为空字符串，Nacos 客户端检测到空值后会调用 `InetUtils` 自动选择非回环地址。

### 5.3 Compose 编排

在 `docker/docker-compose.yml` 追加 7 个服务，统一使用 `profiles: [app]`。默认 `docker compose up -d` 仍然只启动中间件，现有流程不受影响。

结构示例（其余服务同构）：

```yaml
  ticket-user-service:
    profiles: [app]
    image: ticket-cloud/ticket-user-service:${TICKET_IMAGE_TAG:-1.0.0-SNAPSHOT}
    container_name: tc-user-service
    environment:
      SPRING_PROFILES_ACTIVE: docker
      SERVER_PORT: 8081
      SPRING_CLOUD_NACOS_CONFIG_SERVER_ADDR: nacos:8848
    volumes:
      - ../ticket-user-service/logs:/app/logs
    depends_on:
      mysql:
        condition: service_healthy
      nacos:
        condition: service_started
    healthcheck:
      test: ["CMD-SHELL", "curl -fsS http://127.0.0.1:$$SERVER_PORT/actuator/health || exit 1"]
      interval: 10s
      timeout: 5s
      retries: 12
      start_period: 60s
    mem_limit: 512m
    restart: unless-stopped
    networks:
      - default
```

约定：

- 公共字段（`profiles`、`restart`、`healthcheck`、`mem_limit`、`depends_on`）用 YAML anchor 收敛，每个服务只写自己的 `container_name`、`SERVER_PORT`、日志挂载和特殊依赖。
- compose 只声明 `image:`，不声明 `build:`。镜像由 `scripts/build-images.sh` 预先生成；`docker-up.sh` 启动前检查镜像是否存在，缺失时提示先构建。
- 只有 `ticket-gateway` 声明端口：`ports: ["127.0.0.1:8080:8080"]`。
- 6 个内部服务不发布端口，只加入 compose 默认网络。
- `depends_on` 只声明该服务真正依赖的中间件：gateway 只依赖 nacos；user 依赖 mysql/seata/nacos；movie 依赖 mysql/nacos；seat 依赖 mysql/redis/seata/nacos；order 依赖 mysql/redis/kafka/rocketmq/seata/nacos；payment 依赖 mysql/kafka/nacos；notification 依赖 redis/kafka/nacos。
- `mem_limit: 512m` 配 `MaxRAMPercentage=75`，每个服务可用约 384MB 堆。若出现 OOM 调整到 640m。
- 日志通过 bind mount 写回宿主机对应模块目录，Filebeat 的扫描规则不变。

启动顺序：

1. `docker compose up -d` 启动中间件。
2. 等待 MySQL / Redis / RocketMQ 通过 healthcheck、Nacos 端口可连接。
3. `docker compose --profile app up -d` 启动 7 个服务。

服务注册失败时应用会启动失败并退出。`restart: unless-stopped` 会让它自动重试，但正常路径应由启动脚本保证 Nacos 已就绪。

### 5.4 可观测与日志

| 组件 | 改动 |
|---|---|
| Prometheus | `docker/prometheus/prometheus.yml` 中 7 个 target 从 `host.docker.internal:808x` 改为 `ticket-xxx:808x` |
| Filebeat | 不改配置。服务日志通过 bind mount 回到宿主机原目录，现有通配符继续生效 |
| Zipkin | 服务端/客户端配置改 `zipkin:9411`，其余不变 |
| Sentinel Dashboard | 地址改 `sentinel-dashboard:8858`；客户端 API 端口 8719 在容器网络内互通 |
| Nacos 控制台 | 仍然发布在宿主 8849；实例列表中的 IP 会显示为 172.x，属预期 |
| Grafana / Alertmanager | 不改。数据源和面板 provisioning 与抓取目标无关 |
| Kafka / MySQL / Redis exporter | 不改，本来就在 compose 网络内 |

Prometheus 必须用容器服务名抓取，不能沿用 `host.docker.internal`。原因是服务端口只发布到 `127.0.0.1`，容器经 `host.docker.internal` 访问不到宿主回环地址上的端口映射。改容器名后是网络内直连，同时少一层端口转发。

### 5.5 脚本

| 脚本 | 类型 | 内容 |
|---|---|---|
| `scripts/build-images.sh` | 新增 | 宿主 `mvn package` 后逐模块 `docker build`，生成 7 个镜像 |
| `scripts/docker-up.sh` | 新增 | 检查镜像存在 → 起中间件 → 等 Nacos 端口就绪 → `docker compose --profile app up -d` → 轮询 7 个容器健康 |
| `scripts/docker-down.sh` | 新增 | `docker compose --profile app stop`，保留数据卷 |
| `scripts/status.sh` | 修改 | 自动识别容器模式：容器存在时用 `docker inspect` 读 health，否则回退到宿主端口探测 |
| `scripts/verify-observability.sh` | 修改 | 单服务 `/actuator/prometheus` 探测改为读 Prometheus targets API；其余检查不变 |
| `scripts/smoke-test.sh` | 不改 | 只走 `127.0.0.1:8080`，仍然可用 |
| `scripts/start-services.sh` / `stop-services.sh` | 不改 | 继续服务宿主模式 |
| `scripts/env-check.sh` | 不改 | 容器模式下 8081–8087 未被占用，不会误报 |

`docker-up.sh` 的等待策略：

1. 轮询 `127.0.0.1:8848` 可连接，最多 120 秒。
2. 启动 app profile。
3. 对 7 个容器轮询 `docker inspect -f '{{.State.Health.Status}}'`，全部 `healthy` 后退出；任一 `unhealthy` 打印 `docker logs` 末尾并返回非零。

### 5.6 配置与镜像参数

`docker/.env` 与 `docker/.env.example` 新增：

```text
# 自建服务镜像 tag
TICKET_IMAGE_TAG=1.0.0-SNAPSHOT
```

不新增口令项。容器内的数据库口令仍来自各服务 `application.yml` 的本地开发默认值，与宿主模式一致。

## 6. 风险与处理

| 风险 | 影响 | 处理 |
|---|---|---|
| 忘记先打包就构建镜像 | `COPY target/*.jar` 失败，或带入旧 jar | `build-images.sh` 强制先执行 `build.sh`；`docker-up.sh` 检查镜像是否存在 |
| 宿主 Maven/JDK 版本不一致 | 编译结果与预期不同 | 项目固定 JDK 17 + Maven 3.9，`env-check.sh` 已校验 |
| `mvn clean` 被运行中的宿主服务锁住 | 构建失败 | `scripts/build.sh` 会先停止宿主模式的服务，现有逻辑已处理 |
| Nacos 未就绪时服务注册失败 | 服务退出重启 | 启动脚本门控 + `restart: unless-stopped` |
| 只发布网关，单服务无法从宿主直接访问 | 调试不便 | `docker compose exec` / 挂载日志 / 必要时临时加端口 |
| Sentinel 客户端 IP 在容器内自动选择 | Dashboard 看不到实例 | 容器网络内自动取 172.x，Dashboard 可直连；验证阶段确认 |
| 7 个 JVM + 中间件内存 | 8GB 机器吃紧 | 每服务 512m，MaxRAMPercentage 75；不开 observability 时约 9GB |
| Docker Hub 拉取基础镜像慢 | 首次构建阻塞 | 基础镜像 tag 可替换为国内镜像源，Dockerfile 中集中两处 |
| Windows bind mount 日志目录 | 权限或路径问题 | Docker Desktop 默认共享 C 盘；日志目录已存在或由 Docker 创建 |
| RocketMQ brokerIP1 为 127.0.0.1 | 外部客户端不可用 | 服务只连 Proxy 的 `rocketmq:18081`；broker 与 proxy 同容器，不影响 |

## 7. 验证方案

按顺序执行，每步通过后再进入下一步：

1. **单服务构建**：`scripts/build-images.sh` 先只构建 `ticket-gateway`，确认宿主打包和 `COPY target/*.jar` 正常，镜像可启动。
2. **中间件**：`docker compose up -d`，MySQL / Redis / RocketMQ 健康，Nacos 8848 可连接。
3. **全部服务**：`docker compose --profile app up -d`，`docker compose ps` 中 7 个服务 `healthy`。
4. **网关**：`curl http://127.0.0.1:8080/actuator/health` 返回 `UP`。
5. **注册发现**：Nacos 控制台 `127.0.0.1:8849` 能看到 7 个服务，IP 均为 172.x，状态健康。
6. **业务**：`scripts/smoke-test.sh` 端到端购票通过。
7. **日志**：宿主机 `ticket-<service>/logs/*.json` 有新文件；Filebeat 将日志写入 ES，Kibana 可查。
8. **指标**：Prometheus targets 全部 `UP`；Grafana 面板有数据。
9. **链路**：Zipkin `127.0.0.1:9411` 能查到冒烟请求的完整链路。
10. **资源**：`docker stats` 观察 7 个服务内存，稳定后记录实际值。

## 8. 交付物

新增：

- `docker/service.Dockerfile`
- `ticket-*/src/main/resources/application-docker.yml` × 7
- `scripts/build-images.sh`
- `scripts/docker-up.sh`
- `scripts/docker-down.sh`
- 本设计文档

修改：

- `docker/docker-compose.yml`：追加 7 个服务，并在 `x-app-env` 注入 `SPRING_CLOUD_NACOS_CONFIG_SERVER_ADDR=nacos:8848`
- `docker/prometheus/prometheus.yml`：抓取目标改为容器服务名
- `scripts/status.sh`：容器模式识别
- `scripts/verify-observability.sh`：指标端点探测方式
- `docker/.env` 与 `docker/.env.example`：镜像 tag
- `README.md`：增加「容器化运行」一节
- `docs/演练手册.md`：补充容器模式的操作与排障

## 9. 实施顺序

1. 构建链路：`docker/service.Dockerfile` + `scripts/build-images.sh`，先跑通 gateway 单镜像。
2. 配置覆盖：7 个 `application-docker.yml`、Nacos import 参数、注册 IP。
3. 编排：compose 7 个服务、健康检查、启动脚本。
4. 观测与脚本：Prometheus 目标、status / verify 脚本改造。
5. 全量验证与文档更新。

预计工作量约半个工作日。宿主构建可复用现有脚本，主要时间花在容器地址覆盖、启动顺序和健康检查调试上。

## 10. 后续事项（不在本次范围）

- CI/CD：宿主构建 + 镜像 COPY 的形态在 CI 中同样通用，后续只需拆分测试 job、缓存 Maven 依赖、推送镜像仓库。
- 前端容器化：增加 Nginx 镜像托管构建产物并反向代理网关。
- 生产化：密钥外置、非 root 运行、资源配额、TLS、镜像扫描。
