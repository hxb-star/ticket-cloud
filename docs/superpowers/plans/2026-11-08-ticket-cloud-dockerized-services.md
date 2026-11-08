# ticket_cloud 微服务容器化（方案 A）实现计划

> **面向 AI 代理的工作者：** 必需子技能：使用 superpowers:subagent-driven-development（推荐）或 superpowers:executing-plans 逐任务实现此计划。步骤使用复选框（`- [ ]`）语法来跟踪进度。

**目标：** 把 7 个 Spring Boot 微服务装进 Docker，用 compose profile 一键启动，只对外发布网关 8080，宿主模式保持可用。

**架构：** 宿主机 `mvn package` 产出可执行 JAR → 单阶段 JRE 镜像只 COPY JAR → compose 网络内以服务名互相访问 → 网关发布到 `127.0.0.1:8080`。容器地址通过各服务的 `application-docker.yml` 覆盖，日志通过 bind mount 回写宿主机供 Filebeat 采集。

**技术栈：** Spring Boot 3.5 / Docker Compose v2 / eclipse-temurin 17 JRE / Nacos / Kafka / RocketMQ / Seata / Sentinel / Zipkin / Prometheus / Filebeat

**依据规格：** `docs/superpowers/specs/2026-11-08-ticket-cloud-dockerized-services-design.md`

**前置：**

- JDK 17 与 Maven 3.9 可执行（`java -version`、`mvn -v`）
- Docker Desktop 已启动
- 已在 `docker/` 下执行过 `cp .env.example .env`
- 当前分支：`feat/ticket-cloud`

---

## 已核实的事实

| 事实 | 结论 |
|---|---|
| MySQL 宿主端口 | `3307`，容器内 `3306` |
| Kafka listener | compose 已有 `INTERNAL://kafka:9094`，广播 `kafka:9094`，容器直接可用 |
| RocketMQ Proxy gRPC | 容器内监听 `18081`，宿主映射 `18081` |
| Seata 客户端注册方式 | 所有服务用 `registry.type: file` + `grouplist`，地址改为 `seata:8091` 即可 |
| Nacos 客户端端口 | `8848` 主端口 + `9848` gRPC，容器网络内互通，无需额外发布 |
| 会拉 Nacos 配置的服务 | seat / order / payment，均使用 `spring.config.import` |
| 有 Sentinel Dashboard 配置的服务 | gateway / movie / order |
| 有 Kafka 的服务 | order / payment / notification |
| 有 Redis 的服务 | seat / order / notification |
| 有 Seata 的服务 | user / seat / order |
| 有 RocketMQ 的服务 | order |
| 有 MySQL 的服务 | user / movie / seat / order / payment |
| 宿主机健康检查 | 只有网关 8080 会发布，其余服务用 `docker inspect` 读容器健康 |
| compose 已有 healthcheck | mysql / redis / rocketmq 有；nacos / kafka 没有 |
| 日志路径 | logback 写相对路径 `logs/`，容器工作目录 `/app`，挂载后落在宿主模块目录 |

### 待验证假设（执行时必须先确认）

| 项 | 验证方式 | 失败时处置 |
|---|---|---|
| `spring.cloud.nacos.discovery.ip: ""` 会触发自动选择容器 IP | 任务 2 步骤 14 查 Nacos 实例 IP | 改为显式传递容器 IP 的启动参数，或设置 `spring.cloud.inetutils.preferred-networks` |
| Nacos config import 的 `serverAddr` 占位符可用 | 任务 2 步骤 12 看启动日志是否有配置拉取失败 | 改用环境变量 `SPRING_CLOUD_NACOS_CONFIG_SERVER_ADDR` 注入 |
| `COPY target/*.jar` 只匹配到一个可执行 jar | 任务 1 步骤 5 构建输出 | 改成固定文件名 `target/ticket-<svc>-1.0.0-SNAPSHOT.jar` |
| Sentinel Dashboard 能访问容器的客户端端口 8719 | 任务 3 步骤 6 打开 Sentinel 控制台 | 在 docker profile 中设置 `spring.cloud.sentinel.transport.client-ip` |
| Compose 支持 YAML anchor 合并 `environment` | 任务 2 步骤 10 `docker compose config` | 展开为 7 份完整定义，不使用 anchor |

---

## 文件结构

### 新增

| 文件 | 职责 |
|---|---|
| `docker/service.Dockerfile` | 所有服务共用的运行镜像定义 |
| `scripts/build-images.sh` | 宿主打包 + 逐模块构建镜像 |
| `scripts/docker-up.sh` | 检查镜像、启动中间件、等待 Nacos、启动服务、等待健康 |
| `scripts/docker-down.sh` | 停止 7 个服务容器，保留中间件和数据卷 |
| `ticket-gateway/src/main/resources/application-docker.yml` | 网关容器地址覆盖 |
| `ticket-user-service/src/main/resources/application-docker.yml` | 用户服务容器地址覆盖 |
| `ticket-movie-service/src/main/resources/application-docker.yml` | 影片服务容器地址覆盖 |
| `ticket-seat-service/src/main/resources/application-docker.yml` | 座位服务容器地址覆盖 |
| `ticket-order-service/src/main/resources/application-docker.yml` | 订单服务容器地址覆盖 |
| `ticket-payment-service/src/main/resources/application-docker.yml` | 支付服务容器地址覆盖 |
| `ticket-notification-service/src/main/resources/application-docker.yml` | 通知服务容器地址覆盖 |

### 修改

| 文件 | 改动 |
|---|---|
| `docker/docker-compose.yml` | 顶部加 anchor，默认服务后追加 7 个 `profiles: [app]` 服务 |
| `docker/prometheus/prometheus.yml` | `ticket-services` 抓取目标改为容器服务名 |
| `ticket-seat-service/src/main/resources/application.yml` | Nacos import URL 加 `serverAddr` 参数 |
| `ticket-order-service/src/main/resources/application.yml` | 同上 |
| `ticket-payment-service/src/main/resources/application.yml` | 同上 |
| `scripts/status.sh` | 优先读容器健康状态 |
| `scripts/verify-observability.sh` | 第 1 节改为容器健康检查 |
| `docker/.env`、`docker/.env.example` | 可选：新增 `TICKET_IMAGE_TAG`（红线操作，修改前必须征得用户同意） |
| `README.md` | 增加「容器化运行」一节 |
| `docs/演练手册.md` | 新增第 16 章「容器化运行」 |

---

## 任务 1：镜像构建链路

**文件：**
- 创建：`docker/service.Dockerfile`
- 创建：`scripts/build-images.sh`
- 修改（可选，红线）：`docker/.env`、`docker/.env.example`

- [ ] **步骤 1：先确认目标镜像不存在**

运行：

```bash
docker image inspect ticket-cloud/ticket-gateway:1.0.0-SNAPSHOT
```

预期：报错 `Error: No such image`。

- [ ] **步骤 2：创建 `docker/service.Dockerfile`**

```dockerfile
FROM eclipse-temurin:17-jre-jammy

# compose 的 healthcheck 依赖 curl，基础镜像默认没有
RUN apt-get update && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/*

WORKDIR /app

# 构建上下文是服务模块目录，jar 由 scripts/build.sh 生成
COPY target/*.jar /app/app.jar

ENV TZ=Asia/Shanghai \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:+ExitOnOutOfMemoryError"

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

- [ ] **步骤 3：创建 `scripts/build-images.sh`**

```bash
#!/usr/bin/env bash
# 构建 7 个微服务镜像。
# 前置：JDK 17、Maven 3.9、Docker Desktop 已启动。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# 与 compose 共用同一份 tag；docker/.env 不会自动进入 bash
if [ -f docker/.env ]; then
  set -a
  # shellcheck disable=SC1091
  . ./docker/.env
  set +a
fi
TAG="${TICKET_IMAGE_TAG:-1.0.0-SNAPSHOT}"

SERVICES=(
  ticket-gateway
  ticket-user-service
  ticket-movie-service
  ticket-seat-service
  ticket-order-service
  ticket-payment-service
  ticket-notification-service
)

echo "== 宿主打包 =="
"$ROOT/scripts/build.sh" --skip-tests

for svc in "${SERVICES[@]}"; do
  jar="$ROOT/$svc/target/${svc}-1.0.0-SNAPSHOT.jar"
  [ -f "$jar" ] || { echo "缺少 $jar"; exit 1; }
  echo "== 构建镜像 ticket-cloud/${svc}:${TAG} =="
  docker build -f docker/service.Dockerfile \
    -t "ticket-cloud/${svc}:${TAG}" "$ROOT/$svc"
done

echo "全部镜像构建完成"
```

- [ ] **步骤 4：赋可执行权限**

```bash
chmod +x scripts/build-images.sh
```

- [ ] **步骤 5：先构建单个服务验证链路**

运行：

```bash
bash scripts/build.sh --skip-tests
docker build -f docker/service.Dockerfile \
  -t ticket-cloud/ticket-gateway:1.0.0-SNAPSHOT \
  ticket-gateway
```

预期：最后出现 `naming to docker.io/ticket-cloud/ticket-gateway:1.0.0-SNAPSHOT`，没有 `COPY failed`。

如果报 `COPY failed: no source files were specified`，说明 `target/*.jar` 没有匹配到文件，按「待验证假设」改为固定文件名。

- [ ] **步骤 6：验证镜像内容**

运行：

```bash
docker image inspect ticket-cloud/ticket-gateway:1.0.0-SNAPSHOT \
  --format '{{.Config.Entrypoint}} {{.Config.Env}} {{.Size}}'
```

预期：输出包含 `[java -jar /app/app.jar]`、`TZ=Asia/Shanghai`、`JAVA_TOOL_OPTIONS=...`，大小约 300–400MB。

再运行：

```bash
docker run --rm --entrypoint ls ticket-cloud/ticket-gateway:1.0.0-SNAPSHOT /app/app.jar
docker run --rm --entrypoint java ticket-cloud/ticket-gateway:1.0.0-SNAPSHOT -version
docker run --rm --entrypoint curl ticket-cloud/ticket-gateway:1.0.0-SNAPSHOT -fsS --version
```

预期：三行分别打印 `/app/app.jar`、`openjdk version "17..."`、`curl 7.x`。

- [ ] **步骤 7（可选，红线操作）：添加镜像 tag 变量**

**先询问用户**是否允许修改 `docker/.env` 和 `docker/.env.example`。用户可以拒绝，拒绝后跳过本步，脚本和 compose 的默认值 `1.0.0-SNAPSHOT` 仍可用。

在 `docker/.env.example` 的「镜像 tag」段末尾加：

```text
# 自建服务镜像 tag（scripts/build-images.sh 与 compose 共用）
TICKET_IMAGE_TAG=1.0.0-SNAPSHOT
```

在 `docker/.env` 同样位置加同一行。

- [ ] **步骤 8：Commit（先展示变更摘要并征得用户同意）**

```bash
git add docker/service.Dockerfile scripts/build-images.sh
git commit -m "build: add service image build chain"
```

---

## 任务 2：容器配置与 Compose 编排

**文件：**
- 创建：7 个 `ticket-*/src/main/resources/application-docker.yml`
- 修改：`ticket-seat-service/src/main/resources/application.yml`
- 修改：`ticket-order-service/src/main/resources/application.yml`
- 修改：`ticket-payment-service/src/main/resources/application.yml`
- 修改：`docker/docker-compose.yml`
- 创建：`scripts/docker-up.sh`
- 创建：`scripts/docker-down.sh`

- [ ] **步骤 1：确认 compose 当前没有 app 服务**

运行：

```bash
cd docker
docker compose --profile app config --services
```

预期：只列出中间件（mysql、redis、nacos、seata、sentinel-dashboard、zipkin、kafka、rocketmq-namesrv、rocketmq），没有任何 `ticket-*`。

- [ ] **步骤 2：创建网关注入配置**

创建 `ticket-gateway/src/main/resources/application-docker.yml`：

```yaml
spring:
  cloud:
    nacos:
      discovery:
        server-addr: nacos:8848
        # 容器内只有一个 eth0，空值让 Nacos 自动选择非回环地址
        ip: ""
    sentinel:
      transport:
        dashboard: sentinel-dashboard:8858
      datasource:
        gw-flow:
          nacos:
            server-addr: nacos:8848

management:
  zipkin:
    tracing:
      endpoint: http://zipkin:9411/api/v2/spans
```

- [ ] **步骤 3：创建用户服务配置**

创建 `ticket-user-service/src/main/resources/application-docker.yml`：

```yaml
spring:
  cloud:
    nacos:
      discovery:
        server-addr: nacos:8848
        ip: ""
  datasource:
    url: jdbc:mysql://mysql:3306/ticket_user?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false

seata:
  service:
    grouplist:
      default: seata:8091

management:
  zipkin:
    tracing:
      endpoint: http://zipkin:9411/api/v2/spans
```

- [ ] **步骤 4：创建影片服务配置**

创建 `ticket-movie-service/src/main/resources/application-docker.yml`：

```yaml
spring:
  cloud:
    nacos:
      discovery:
        server-addr: nacos:8848
        ip: ""
    sentinel:
      transport:
        dashboard: sentinel-dashboard:8858
      datasource:
        hot:
          nacos:
            server-addr: nacos:8848
  datasource:
    url: jdbc:mysql://mysql:3306/ticket_movie?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false

management:
  zipkin:
    tracing:
      endpoint: http://zipkin:9411/api/v2/spans
```

- [ ] **步骤 5：创建座位服务配置并修改 import URL**

创建 `ticket-seat-service/src/main/resources/application-docker.yml`：

```yaml
spring:
  cloud:
    nacos:
      config:
        server-addr: nacos:8848
      discovery:
        server-addr: nacos:8848
        ip: ""
  datasource:
    url: jdbc:mysql://mysql:3306/ticket_seat?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false
  data:
    redis:
      host: redis

seata:
  service:
    grouplist:
      default: seata:8091

management:
  zipkin:
    tracing:
      endpoint: http://zipkin:9411/api/v2/spans
```

修改 `ticket-seat-service/src/main/resources/application.yml`，把：

```yaml
      - optional:nacos:ticket-seat-service.yaml?group=TICKET_GROUP&refreshEnabled=true
```

改为：

```yaml
      - optional:nacos:ticket-seat-service.yaml?group=TICKET_GROUP&refreshEnabled=true&serverAddr=${NACOS_SERVER_ADDR:127.0.0.1:8848}
```

- [ ] **步骤 6：创建订单服务配置并修改 import URL**

创建 `ticket-order-service/src/main/resources/application-docker.yml`：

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

ticket:
  rocketmq:
    endpoints: rocketmq:18081

seata:
  service:
    grouplist:
      default: seata:8091

management:
  zipkin:
    tracing:
      endpoint: http://zipkin:9411/api/v2/spans
```

修改 `ticket-order-service/src/main/resources/application.yml`，把：

```yaml
      - optional:nacos:ticket-order-service.yaml?group=TICKET_GROUP&refreshEnabled=true
```

改为：

```yaml
      - optional:nacos:ticket-order-service.yaml?group=TICKET_GROUP&refreshEnabled=true&serverAddr=${NACOS_SERVER_ADDR:127.0.0.1:8848}
```

- [ ] **步骤 7：创建支付服务配置并修改 import URL**

创建 `ticket-payment-service/src/main/resources/application-docker.yml`：

```yaml
spring:
  cloud:
    nacos:
      config:
        server-addr: nacos:8848
      discovery:
        server-addr: nacos:8848
        ip: ""
  datasource:
    url: jdbc:mysql://mysql:3306/ticket_payment?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false
  kafka:
    bootstrap-servers: kafka:9094

management:
  zipkin:
    tracing:
      endpoint: http://zipkin:9411/api/v2/spans
```

修改 `ticket-payment-service/src/main/resources/application.yml`，把：

```yaml
      - optional:nacos:ticket-payment-service.yaml?group=TICKET_GROUP&refreshEnabled=true
```

改为：

```yaml
      - optional:nacos:ticket-payment-service.yaml?group=TICKET_GROUP&refreshEnabled=true&serverAddr=${NACOS_SERVER_ADDR:127.0.0.1:8848}
```

- [ ] **步骤 8：创建通知服务配置**

创建 `ticket-notification-service/src/main/resources/application-docker.yml`：

```yaml
spring:
  cloud:
    nacos:
      discovery:
        server-addr: nacos:8848
        ip: ""
  data:
    redis:
      host: redis
  kafka:
    bootstrap-servers: kafka:9094

management:
  zipkin:
    tracing:
      endpoint: http://zipkin:9411/api/v2/spans
```

- [ ] **步骤 9：在 compose 顶部定义 anchor**

打开 `docker/docker-compose.yml`，在 `name: ticket-cloud` 之后、`services:` 之前插入：

```yaml
# 微服务公共字段。x- 前缀是 compose 的扩展字段，不会被当成服务。
x-app-common: &app-common
  profiles: [app]
  restart: unless-stopped
  mem_limit: 512m
  healthcheck:
    test: ["CMD-SHELL", "curl -fsS http://127.0.0.1:$$SERVER_PORT/actuator/health || exit 1"]
    interval: 10s
    timeout: 5s
    retries: 12
    start_period: 60s

x-app-env: &app-env
  SPRING_PROFILES_ACTIVE: docker
  NACOS_SERVER_ADDR: nacos:8848
```

- [ ] **步骤 10：在 compose 末尾追加 7 个服务**

把下面整段追加到 `docker/docker-compose.yml` 文件末尾的顶层 `volumes:` 之前（注意不是某个服务内部的 `volumes:`）：

```yaml
  # ==================== 微服务（--profile app） ====================

  ticket-gateway:
    <<: *app-common
    image: ticket-cloud/ticket-gateway:${TICKET_IMAGE_TAG:-1.0.0-SNAPSHOT}
    container_name: tc-gateway
    environment:
      <<: *app-env
      SERVER_PORT: 8080
    ports:
      - "127.0.0.1:8080:8080"
    volumes:
      - ../ticket-gateway/logs:/app/logs
    depends_on:
      nacos:
        condition: service_started

  ticket-user-service:
    <<: *app-common
    image: ticket-cloud/ticket-user-service:${TICKET_IMAGE_TAG:-1.0.0-SNAPSHOT}
    container_name: tc-user-service
    environment:
      <<: *app-env
      SERVER_PORT: 8081
    volumes:
      - ../ticket-user-service/logs:/app/logs
    depends_on:
      mysql:
        condition: service_healthy
      seata:
        condition: service_started
      nacos:
        condition: service_started

  ticket-movie-service:
    <<: *app-common
    image: ticket-cloud/ticket-movie-service:${TICKET_IMAGE_TAG:-1.0.0-SNAPSHOT}
    container_name: tc-movie-service
    environment:
      <<: *app-env
      SERVER_PORT: 8082
    volumes:
      - ../ticket-movie-service/logs:/app/logs
    depends_on:
      mysql:
        condition: service_healthy
      nacos:
        condition: service_started

  ticket-seat-service:
    <<: *app-common
    image: ticket-cloud/ticket-seat-service:${TICKET_IMAGE_TAG:-1.0.0-SNAPSHOT}
    container_name: tc-seat-service
    environment:
      <<: *app-env
      SERVER_PORT: 8083
    volumes:
      - ../ticket-seat-service/logs:/app/logs
    depends_on:
      mysql:
        condition: service_healthy
      redis:
        condition: service_healthy
      seata:
        condition: service_started
      nacos:
        condition: service_started

  ticket-order-service:
    <<: *app-common
    image: ticket-cloud/ticket-order-service:${TICKET_IMAGE_TAG:-1.0.0-SNAPSHOT}
    container_name: tc-order-service
    environment:
      <<: *app-env
      SERVER_PORT: 8085
    volumes:
      - ../ticket-order-service/logs:/app/logs
    depends_on:
      mysql:
        condition: service_healthy
      redis:
        condition: service_healthy
      rocketmq:
        condition: service_healthy
      kafka:
        condition: service_started
      seata:
        condition: service_started
      nacos:
        condition: service_started

  ticket-payment-service:
    <<: *app-common
    image: ticket-cloud/ticket-payment-service:${TICKET_IMAGE_TAG:-1.0.0-SNAPSHOT}
    container_name: tc-payment-service
    environment:
      <<: *app-env
      SERVER_PORT: 8086
    volumes:
      - ../ticket-payment-service/logs:/app/logs
    depends_on:
      mysql:
        condition: service_healthy
      kafka:
        condition: service_started
      nacos:
        condition: service_started

  ticket-notification-service:
    <<: *app-common
    image: ticket-cloud/ticket-notification-service:${TICKET_IMAGE_TAG:-1.0.0-SNAPSHOT}
    container_name: tc-notification-service
    environment:
      <<: *app-env
      SERVER_PORT: 8087
    volumes:
      - ../ticket-notification-service/logs:/app/logs
    depends_on:
      redis:
        condition: service_healthy
      kafka:
        condition: service_started
      nacos:
        condition: service_started
```

- [ ] **步骤 11：验证 compose 语法和服务列表**

运行：

```bash
cd docker
docker compose --profile app config --services
docker compose --profile app config > /dev/null && echo "compose ok"
```

预期：服务列表包含 7 个 `ticket-*` 和原有中间件；第二条打印 `compose ok`。

如果 anchor 合并报错，按「待验证假设」改成 7 份完整定义。

- [ ] **步骤 12：验证 profile 文件进入 jar**

运行：

```bash
cd ..
bash scripts/build.sh --skip-tests
jar tf ticket-user-service/target/ticket-user-service-1.0.0-SNAPSHOT.jar | grep application-docker.yml
jar tf ticket-order-service/target/ticket-order-service-1.0.0-SNAPSHOT.jar | grep application-docker.yml
```

预期：两条命令各输出一行 `BOOT-INF/classes/application-docker.yml`。

- [ ] **步骤 13：创建 `scripts/docker-up.sh`**

```bash
#!/usr/bin/env bash
# 启动中间件 + 7 个微服务，并等待全部健康。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/docker"

if [ -f .env ]; then
  set -a
  # shellcheck disable=SC1091
  . ./.env
  set +a
fi
TAG="${TICKET_IMAGE_TAG:-1.0.0-SNAPSHOT}"

SERVICES=(
  ticket-gateway
  ticket-user-service
  ticket-movie-service
  ticket-seat-service
  ticket-order-service
  ticket-payment-service
  ticket-notification-service
)

echo "== 检查镜像 =="
for svc in "${SERVICES[@]}"; do
  image="ticket-cloud/${svc}:${TAG}"
  docker image inspect "$image" >/dev/null 2>&1 || {
    echo "缺少镜像 $image"
    echo "请先执行 scripts/build-images.sh"
    exit 1
  }
done

echo "== 启动中间件 =="
docker compose up -d

echo "== 等待 Nacos 8848 / 9848 =="
NACOS_OK=0
for _ in $(seq 1 60); do
  if (exec 3<>/dev/tcp/127.0.0.1/8848) 2>/dev/null \
     && (exec 3<>/dev/tcp/127.0.0.1/9848) 2>/dev/null; then
    NACOS_OK=1
    break
  fi
  sleep 2
done
[ "$NACOS_OK" -eq 1 ] || { echo "Nacos 未就绪"; exit 1; }
echo "  Nacos OK"

echo "== 启动微服务 =="
docker compose --profile app up -d

echo "== 等待容器健康（最多 120 秒/服务） =="
for svc in "${SERVICES[@]}"; do
  cname="tc-${svc#ticket-}"
  OK=0
  STATUS=missing
  for _ in $(seq 1 60); do
    STATUS=$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$cname" 2>/dev/null || echo missing)
    if [ "$STATUS" = "healthy" ]; then
      OK=1
      break
    fi
    if [ "$STATUS" = "unhealthy" ] || [ "$STATUS" = "exited" ]; then
      break
    fi
    sleep 2
  done

  if [ "$OK" -eq 1 ]; then
    echo "  $cname OK"
  else
    echo "  $cname 启动失败（$STATUS），日志末尾："
    docker logs --tail 50 "$cname" 2>&1 || true
    exit 1
  fi
done

echo "全部服务已启动"
```

- [ ] **步骤 14：创建 `scripts/docker-down.sh`**

```bash
#!/usr/bin/env bash
# 停止 7 个微服务容器，保留中间件和数据卷。
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT/docker"

docker compose --profile app stop

echo "微服务容器已停止（中间件仍在运行）"
```

- [ ] **步骤 15：赋可执行权限并构建全部镜像**

```bash
chmod +x scripts/docker-up.sh scripts/docker-down.sh
bash scripts/build-images.sh
```

预期：7 个镜像全部构建完成，每个步骤打印 `== 构建镜像 ticket-cloud/... ==`。

- [ ] **步骤 16：启动并等待健康**

运行：

```bash
bash scripts/docker-up.sh
```

预期：最后打印 7 行 `tc-* OK` 和 `全部服务已启动`。

如果某个服务启动失败，先看输出的日志末尾。常见原因：

- `UnknownHostException: mysql`：该服务没有加入 compose 网络，检查 compose 服务定义。
- Nacos 注册失败：确认 `SPRING_PROFILES_ACTIVE=docker` 生效。
- `Access denied`：检查 MySQL 初始化是否完成（`docker inspect -f '{{.State.Health.Status}}' tc-mysql`）。

- [ ] **步骤 17：验证 Nacos 注册 IP 是容器地址**

运行：

```bash
for svc in ticket-gateway ticket-user-service ticket-movie-service ticket-seat-service \
           ticket-order-service ticket-payment-service ticket-notification-service; do
  echo -n "$svc: "
  curl -s "http://127.0.0.1:8848/nacos/v1/ns/instance/list?serviceName=$svc&groupName=DEFAULT_GROUP" \
    | python -c "import json,sys; d=json.load(sys.stdin); print([(h['ip'],h['port'],h['healthy']) for h in d.get('hosts',[])])"
done
```

预期：每个服务输出一个形如 `[('172.x.x.x', 8081, True)]` 的列表，IP 不是 `127.0.0.1`。

如果看到 `127.0.0.1`，说明 `ip: ""` 没有覆盖成功，按「待验证假设」处理。

- [ ] **步骤 18：验证网关可达、内部端口不可达**

运行：

```bash
curl -fsS http://127.0.0.1:8080/actuator/health
echo
curl -s -o /dev/null -w "%{http_code}\n" --max-time 2 http://127.0.0.1:8081/actuator/health
```

预期：第一条输出 `{"status":"UP"...}`；第二条输出 `000`（端口未发布）。

- [ ] **步骤 19：运行冒烟测试**

运行：

```bash
bash scripts/smoke-test.sh
```

预期：脚本最后打印冒烟通过，无失败项。

- [ ] **步骤 20：Commit（先展示变更摘要并征得用户同意）**

```bash
git add docker/docker-compose.yml scripts/docker-up.sh scripts/docker-down.sh \
  ticket-*/src/main/resources/application-docker.yml \
  ticket-seat-service/src/main/resources/application.yml \
  ticket-order-service/src/main/resources/application.yml \
  ticket-payment-service/src/main/resources/application.yml
git commit -m "feat: run microservices in docker compose"
```

---

## 任务 3：观测与日志对齐

**文件：**
- 修改：`docker/prometheus/prometheus.yml`

- [ ] **步骤 1：确认当前抓取目标仍是宿主地址**

运行：

```bash
grep -n "host.docker.internal:808" docker/prometheus/prometheus.yml
```

预期：输出 7 行，端口 8080–8087。

- [ ] **步骤 2：替换 `ticket-services` 抓取配置**

把 `docker/prometheus/prometheus.yml` 中：

```yaml
  - job_name: ticket-services
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ["host.docker.internal:8080"]
        labels: { application: ticket-gateway }
      - targets: ["host.docker.internal:8081"]
        labels: { application: ticket-user-service }
      - targets: ["host.docker.internal:8082"]
        labels: { application: ticket-movie-service }
      - targets: ["host.docker.internal:8083"]
        labels: { application: ticket-seat-service }
      - targets: ["host.docker.internal:8085"]
        labels: { application: ticket-order-service }
      - targets: ["host.docker.internal:8086"]
        labels: { application: ticket-payment-service }
      - targets: ["host.docker.internal:8087"]
        labels: { application: ticket-notification-service }
```

替换为：

```yaml
  - job_name: ticket-services
    metrics_path: /actuator/prometheus
    static_configs:
      - targets: ["ticket-gateway:8080"]
        labels: { application: ticket-gateway }
      - targets: ["ticket-user-service:8081"]
        labels: { application: ticket-user-service }
      - targets: ["ticket-movie-service:8082"]
        labels: { application: ticket-movie-service }
      - targets: ["ticket-seat-service:8083"]
        labels: { application: ticket-seat-service }
      - targets: ["ticket-order-service:8085"]
        labels: { application: ticket-order-service }
      - targets: ["ticket-payment-service:8086"]
        labels: { application: ticket-payment-service }
      - targets: ["ticket-notification-service:8087"]
        labels: { application: ticket-notification-service }
```

同时删除该段上方解释「7 个微服务跑在宿主机上」的 4 行注释，或改写成容器模式说明，避免文档与配置矛盾。

- [ ] **步骤 3：重启 Prometheus 并启动观测栈**

运行：

```bash
cd docker
docker compose --profile observability up -d
docker compose restart prometheus
```

预期：Elasticsearch / Logstash / Kibana / Filebeat / Grafana / AlertManager 启动，Prometheus 重启并重新加载配置。

注意：只改 bind mount 的配置文件不会让 compose 自动重建 Prometheus，必须执行 `restart prometheus`，否则仍按旧目标抓取。

- [ ] **步骤 4：等待并验证 Prometheus targets**

运行：

```bash
for _ in $(seq 1 12); do
  RESULT=$(curl -s http://127.0.0.1:9090/api/v1/targets | python -c "
import json,sys
d=json.loads(sys.stdin.buffer.read().decode('utf-8'))
svc=[t for t in d['data']['activeTargets'] if t['labels'].get('job')=='ticket-services']
print(f\"{sum(1 for t in svc if t['health']=='up')}/{len(svc)}\")
" 2>/dev/null || echo "?/?")
  echo "$RESULT"
  [ "$RESULT" = "7/7" ] && break
  sleep 5
done
```

预期：最终输出 `7/7`。

- [ ] **步骤 5：验证日志进入 Elasticsearch**

先触发一次请求：

```bash
curl -s http://127.0.0.1:8080/api/movie/movies > /dev/null
sleep 10
ls -l ticket-gateway/logs/*.json | tail -3
curl -s 'http://127.0.0.1:9200/ticket-logs-*/_count'
```

预期：`ticket-gateway/logs/` 下有新的 JSON 文件；ES 返回 `"count"` 大于 0。

如果日志文件不存在，检查 compose 日志挂载路径和容器工作目录。

- [ ] **步骤 6：验证 Zipkin 链路与 Sentinel**

运行：

```bash
curl -s http://127.0.0.1:9411/api/v2/services
```

预期：输出中包含 `ticket-gateway`、`ticket-order-service` 等服务名。

打开 http://127.0.0.1:8858 ，确认 Sentinel 控制台能看到 `ticket-gateway` / `ticket-movie-service` / `ticket-order-service`。如果看不到，按「待验证假设」设置 `spring.cloud.sentinel.transport.client-ip`。

- [ ] **步骤 7：Commit（先展示变更摘要并征得用户同意）**

```bash
git add docker/prometheus/prometheus.yml
git commit -m "chore: scrape containerized services by service name"
```

---

## 任务 4：状态脚本与文档

**文件：**
- 修改：`scripts/status.sh`
- 修改：`scripts/verify-observability.sh`
- 修改：`README.md`
- 修改：`docs/演练手册.md`

- [ ] **步骤 1：确认当前 status.sh 在容器模式下误报**

运行：

```bash
bash scripts/status.sh
```

预期：只有 `gateway(:8080) UP`，其余 6 个显示 `DOWN (http=000)`。

- [ ] **步骤 2：修改 `scripts/status.sh` 的服务探测循环**

把：

```bash
echo "== 微服务 =="
for entry in "gateway:8080" "user:8081" "movie:8082" "seat:8083" "order:8085" "payment:8086" "notification:8087"; do
  name="${entry%%:*}"
  port="${entry##*:}"
  code=$(curl -s -o /dev/null -w "%{http_code}" --max-time 2 "http://127.0.0.1:$port/actuator/health" 2>/dev/null || echo "000")
  if [ "$code" = "200" ]; then
    echo "  $name(:$port)  UP"
  else
    echo "  $name(:$port)  DOWN (http=$code)"
  fi
done
```

替换为：

```bash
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

  if docker inspect "$cname" >/dev/null 2>&1; then
    status=$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$cname" 2>/dev/null || echo unknown)
    if [ "$status" = "healthy" ]; then
      echo "  $name(:$port)  UP (container)"
    else
      echo "  $name(:$port)  ${status^^} (container)"
    fi
    continue
  fi

  code=$(curl -s -o /dev/null -w "%{http_code}" --max-time 2 "http://127.0.0.1:$port/actuator/health" 2>/dev/null || echo "000")
  if [ "$code" = "200" ]; then
    echo "  $name(:$port)  UP"
  else
    echo "  $name(:$port)  DOWN (http=$code)"
  fi
done
```

- [ ] **步骤 3：验证 status.sh**

运行：

```bash
bash scripts/status.sh
```

预期：7 行都显示 `UP (container)`。

- [ ] **步骤 4：修改 `scripts/verify-observability.sh` 的第 1 节**

把：

```bash
echo "== 1. 7 个服务的指标端点 =="
for entry in "gateway:8080" "user:8081" "movie:8082" "seat:8083" "order:8085" "payment:8086" "notification:8087"; do
  name="${entry%%:*}"; port="${entry##*:}"
  code=$(curl -s -o /dev/null -w "%{http_code}" --max-time 3 "http://127.0.0.1:$port/actuator/prometheus" 2>/dev/null || echo 000)
  [ "$code" = "200" ] && ok "$name(:$port)" || bad "$name(:$port) http=$code"
done
```

替换为：

```bash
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
```

第 2 节的 Prometheus targets 检查保持原样，它已经会验证 7/7。

- [ ] **步骤 5：验证观测脚本**

运行：

```bash
bash scripts/verify-observability.sh
```

预期：第 1 节 7 个 `✓`，第 2 节 `ticket-services 7/7 up`，最后打印 `观测栈验证通过`。

- [ ] **步骤 6：更新 `README.md`**

在「快速开始」的宿主模式说明之后、地址表之前，插入：

```markdown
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
```

- [ ] **步骤 7：更新 `docs/演练手册.md`**

在「附录 A：端口与地址速查」之前插入：

```markdown
## 第 16 章：容器化运行

### 16.1 启动

```bash
./scripts/build-images.sh
./scripts/docker-up.sh
```

`build-images.sh` 先在宿主执行 `mvn clean install -DskipTests`，再把各模块的
`target/*.jar` COPY 进 JRE 镜像。改代码后必须重新执行它，仅 `docker-up.sh`
不会重建镜像。

### 16.2 与宿主模式的差异

| 项 | 宿主模式 | 容器模式 |
|---|---|---|
| 服务地址 | `127.0.0.1:8080-8087` | 只有网关 `127.0.0.1:8080` |
| 中间件地址 | `127.0.0.1:<宿主端口>` | `<compose 服务名>:<容器端口>` |
| 注册 IP | `127.0.0.1` | 容器 eth0 的 `172.x` |
| 状态检查 | `curl /actuator/health` | `docker inspect` 容器健康状态 |
| 日志 | 直接写模块 `logs/` | bind mount 写回模块 `logs/` |

### 16.3 排障

| 现象 | 检查 |
|---|---|
| 某个服务反复重启 | `docker logs --tail 100 tc-<name>`；常见是 Nacos 未就绪或数据库连不上 |
| Nacos 里实例 IP 是 `127.0.0.1` | `application-docker.yml` 的 `discovery.ip` 没有设为空 |
| 网关 503 | Nacos 里目标服务是否健康；`docker exec tc-gateway curl -s localhost:8080/actuator/health` |
| Prometheus target DOWN | 目标是否写成容器服务名；Prometheus 容器是否与微服务同网络 |
| Kibana 没有日志 | 宿主模块目录是否有新 JSON；`docker logs tc-filebeat` |
| 内存不足 | `docker stats`；每服务 `mem_limit` 512m，可调到 640m |
```

- [ ] **步骤 8：Commit（先展示变更摘要并征得用户同意）**

```bash
git add scripts/status.sh scripts/verify-observability.sh README.md docs/演练手册.md
git commit -m "docs: document dockerized run mode and update status scripts"
```

---

## 最终验收

- [ ] `bash scripts/build-images.sh` 能重新构建全部 7 个镜像。
- [ ] `bash scripts/docker-up.sh` 从零启动后 7 个容器全部 `healthy`。
- [ ] `bash scripts/smoke-test.sh` 端到端购票通过。
- [ ] `bash scripts/status.sh` 显示 7 个服务 `UP (container)`。
- [ ] `bash scripts/verify-observability.sh` 全部通过。
- [ ] Nacos 控制台 `127.0.0.1:8849` 中 7 个实例 IP 均为 `172.x`。
- [ ] `curl http://127.0.0.1:8081/actuator/health` 返回 `000`（内部端口未发布）。
- [ ] 宿主模式 `bash scripts/start-services.sh` 在停止容器后仍能正常运行。

## 回滚

- 停止并删除服务容器：`docker compose --profile app down`（数据卷保留）。
- 删除自建镜像：`docker image rm ticket-cloud/ticket-gateway:1.0.0-SNAPSHOT` 等 7 个。
- 恢复 Prometheus 抓取目标：把 `ticket-services` 的 target 改回 `host.docker.internal:808x`。
- 宿主模式的脚本和配置未被删除，`scripts/start-services.sh` 可直接恢复原流程。
