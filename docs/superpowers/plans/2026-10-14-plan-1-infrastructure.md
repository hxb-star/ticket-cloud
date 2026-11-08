# ticket_cloud 计划 1：基础设施与项目骨架 实现计划

> **面向 AI 代理的工作者：** 必需子技能：使用 superpowers:subagent-driven-development（推荐）或 superpowers:executing-plans 逐任务实现此计划。步骤使用复选框（`- [ ]`）语法来跟踪进度。

**目标：** 让核心中间件在本机 Docker 里跑起来，5 个业务库初始化完毕，并建立可编译的多模块 Maven 骨架与公共模块。

**架构：** 中间件全部通过一份 `docker-compose.yml` 编排，微服务后续在 IDE 本地运行。Maven 采用聚合父 POM + 独立公共模块 `ticket-common`，所有版本在父 POM 的 `dependencyManagement` 中一次性锁定，子模块不写版本号。

**技术栈：** Spring Boot 3.5.16 / Spring Cloud 2025.0.3 / Spring Cloud Alibaba 2025.0.0.0 / Docker Compose / MySQL 8.4 / Redis 7

**依据规格：** `docs/superpowers/specs/2026-10-14-ticket-cloud-design.md`

---

## 已核实的版本矩阵

以下版本号全部通过 HTTP 查询 Maven Central / Docker Hub 元数据核实，**不是凭记忆填写**，可直接使用。

| 组件 | 版本 | 核实方式 |
|---|---|---|
| Spring Boot | 3.5.16 | `spring-boot-starter-parent` maven-metadata，3.5 线最新 |
| Spring Cloud | 2025.0.3 | `spring-cloud-dependencies` maven-metadata，2025.0 线最新 |
| Spring Cloud Alibaba | 2025.0.0.0 | `spring-cloud-alibaba-dependencies` maven-metadata |
| MyBatis-Plus | 3.5.17 | `mybatis-plus-spring-boot3-starter` + `mybatis-plus-jsqlparser` 均为 3.5.17 |
| Redisson | **3.52.0** | 见下方「坐标陷阱 4」——**不是最新版** |
| jjwt | 0.13.0 | `jjwt-api` / `jjwt-impl` / `jjwt-jackson` 三模块布局与 0.12.x 一致 |
| logstash-logback-encoder | 9.0 | 要求 Logback ≥1.5.20；Boot 3.5.16 管理 1.5.34，兼容 |
| sentinel-datasource-nacos | 1.8.9 | 坐标在 `com.alibaba.csp` 下，**不在** `com.alibaba.cloud` |
| micrometer-tracing | 由 Spring Boot BOM 管理 | 不手写版本号 |

**版本对应关系的证据链**（用于将来排查版本问题时回溯）：

```
spring-cloud-dependencies:2025.0.3
  └─ parent: spring-cloud-dependencies-parent:4.3.4
  └─ 管理 spring-cloud-commons:4.3.3
       └─ 构建基线 spring-boot:3.5.15   ← 这就是「SC 2025.0.x → Boot 3.5.x」的实证
spring-cloud-alibaba-dependencies:2025.0.0.0
  └─ parent: spring-cloud-dependencies-parent:4.3.0
  └─ 属性：nacos.client=3.0.3 / sentinel=1.8.9 / seata=2.5.0 / maven.compiler.target=17
```

## 四个已核实的坐标陷阱

这四条会直接导致编译失败或行为异常，且多数中文教程尚未更新。

**1. Gateway 的 artifact 已改名**（Spring Cloud 2025.0 起）

```
旧（已废弃）：spring-cloud-starter-gateway          → spring-cloud-gateway-server
新（本项目用）：spring-cloud-starter-gateway-server-webflux → spring-cloud-gateway-server-webflux
```

**2. `spring-cloud-starter-openfeign` 里的 LoadBalancer 是 `optional`**

查 `spring-cloud-starter-openfeign:4.3.3` 的 POM，`spring-cloud-starter-loadbalancer` 那一项的 `<optional>true</optional>`。optional 依赖**不传递**，所以每个用 Feign 的服务都必须**显式声明** `spring-cloud-starter-loadbalancer`。漏了会报 `No Feign Client for loadBalancing defined`。

**3. `ticket-common` 的 Web 依赖必须是 `optional`**

`ticket-common` 含 `@RestControllerAdvice`、`HttpServletRequest` 等 Web 类型，需要 `spring-boot-starter-web` 才能编译。但 `ticket-gateway` 依赖 `ticket-common`，而 Gateway 必须是 **WebFlux** 栈——如果 `spring-boot-starter-web` 传递进 Gateway，Tomcat 会被拉起，WebFlux 的自动配置让位，Gateway 直接起不来（且报错信息不会指向真正原因）。

因此 `ticket-common` 中的 `spring-boot-starter-web`、`spring-boot-starter-validation`、`spring-cloud-starter-openfeign` 一律标 `<optional>true</optional>`——common 自己能编译，但不向使用方传递。

**4. Redisson 必须用 3.52.0，不能用最新版**

`redisson-spring-boot-starter` 的版本和它内部携带的 `redisson-spring-data-XX` 模块是绑死的，而那个模块**对位的是 Spring Boot 版本**，不是 Redisson 自己的版本号：

| starter 版本 | 携带模块 | 对位 Boot |
|---|---|---|
| **3.52.0** | `redisson-spring-data-35` | **Boot 3.5** ← 用这个 |
| 4.0.0 / 4.5.0 | `redisson-spring-data-40` | Boot 4.0 |
| 4.8.0（当前 release） | `redisson-spring-data-41` | Boot 4.1 |

**"用最新版"在这里是错的**——装 4.8.0 会让 Redisson 的自动装配按 Spring Data Redis 4.1 的接口去装配，在 Boot 3.5 上直接失败。3.52.0 是 3.x 线的最后一版（2025-09-25 发布），也是唯一对位 Boot 3.5 的版本。

**验证命令**（任何时候怀疑版本装错都跑这个）：
```bash
mvn -pl ticket-common dependency:tree -Dincludes=org.redisson:redisson-spring-data-*
```
预期输出中出现 `redisson-spring-data-35:3.52.0`。若是 `-41` 或 `-40`，说明版本选错了。

---

## 文件结构

本计划创建的文件，以及每个文件的职责：

```
ticket_cloud/
├── pom.xml                                   # 聚合父 POM：模块列表 + dependencyManagement 锁全部版本
├── .gitignore                                # 忽略 target/、logs/、.idea/、docker 数据卷
├── docker/
│   ├── .env                                  # 镜像 tag、端口、口令集中管理
│   ├── docker-compose.yml                    # 7 个核心中间件 + 10 个可观测组件（profile 隔离）
│   ├── init-sql/
│   │   ├── 01-init-databases.sql             # 建 5 个 schema + 应用账号
│   │   ├── 02-ticket-user.sql                # user / account / undo_log
│   │   ├── 03-ticket-movie.sql               # movie / cinema / schedule（无 undo_log）
│   │   ├── 04-ticket-seat.sql                # seat / undo_log
│   │   ├── 05-ticket-order.sql               # order / order_item / undo_log
│   │   ├── 06-ticket-payment.sql             # payment（无 undo_log）
│   │   └── 07-seed-data.sql                  # 用户 / 影片 / 影院 / 场次 / 384 座位
│   ├── seata/application.yml                 # Seata Server 注册到 Nacos 的配置
│   ├── logstash/pipeline/logstash.conf       # Kafka → ES 的日志管道（计划 4 用）
│   ├── filebeat/filebeat.yml                 # 采集 JSON 日志 → Kafka（计划 4 用）
│   ├── prometheus/prometheus.yml             # 最小可解析版本，计划 4 补全
│   ├── prometheus/alert-rules.yml            # 空规则组，计划 4 补全
│   └── alertmanager/alertmanager.yml         # 最小可解析版本，计划 4 补全
└── ticket-common/
    ├── pom.xml                               # Web 依赖全部 optional，不向下游传递
    └── src/
        ├── main/java/com/ticketcloud/common/
        │   ├── result/Result.java            # 统一响应体
        │   ├── result/ResultCode.java        # 状态码枚举
        │   ├── exception/BusinessException.java
        │   ├── exception/GlobalExceptionHandler.java
        │   ├── context/UserContext.java      # 读取网关注入的 X-User-Id
        │   ├── feign/FeignTraceInterceptor.java       # 透传 X-User-Id 与 traceId
        │   └── feign/TicketFeignAutoConfiguration.java # 条件装配，Gateway 不受影响
        ├── main/resources/logback-spring.xml # JSON 日志 + traceId 输出
        ├── main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
        └── test/java/com/ticketcloud/common/
            ├── result/ResultTest.java
            └── exception/GlobalExceptionHandlerTest.java
```

**本计划不创建的**（属于后续计划）：`docker/nacos/`（配置导入源，计划 3）、`docker/grafana/provisioning/`（计划 4）、7 个服务模块、`scripts/`、`docs/` 下的手册章节。

**为什么 `ticket-common` 只放这些**：它只装**真正跨全部服务复用**的东西——响应格式、异常约定、身份与链路透传、日志格式。业务代码、DTO、实体一律不放，避免它长成一个什么都往里塞的垃圾抽屉。

---

## 任务 1：环境准备（WSL2 + Docker Desktop + 镜像加速）

**文件：** 无代码产出。本任务产出的是「能跑 Docker 的本机环境」。

- [x] **步骤 1：确认虚拟化已启用**

运行（管理员 PowerShell）：
```powershell
Get-ComputerInfo -Property "HyperVRequirementVirtualizationFirmwareEnabled","HyperVisorPresent"
```
预期：`HyperVRequirementVirtualizationFirmwareEnabled : True`。

若为 False，需先进 BIOS 开启 VT-x/AMD-V。**此步不通，后面全部白做。**

- [x] **步骤 2：安装 WSL2**

运行（管理员 PowerShell）：
```powershell
wsl --install
```
装完**必须重启**。重启后再次运行 `wsl --install`，预期输出「已安装适用于 Linux 的 Windows 子系统」或直接列出已安装发行版。

- [x] **步骤 3：验证 WSL2 而非 WSL1**

运行：
```bash
wsl --list --verbose
```
预期：`VERSION` 列为 `2`。若为 `1`，运行 `wsl --set-default-version 2` 后重建发行版。

**与 VMware 的冲突说明**：WSL2 需要「Windows 虚拟机监控程序平台」。VMware Workstation 16 及以上支持与之共存；更早的版本会报「VMware Workstation 与 Hyper-V 不兼容」。若你的 VMware 版本较老且仍需使用，需二选一。

- [x] **步骤 4：安装 Docker Desktop**

从 `https://www.docker.com/products/docker-desktop/` 下载 Windows 版安装包。安装时**勾选** "Use WSL 2 instead of Hyper-V"。

安装后启动 Docker Desktop，等待状态栏显示 "Engine running"。

- [x] **步骤 5：配置国内镜像加速器**

Docker Desktop → Settings → Docker Engine，替换 JSON 为：

```json
{
  "registry-mirrors": [
    "https://docker.1panel.live",
    "https://docker.1ms.run"
  ],
  "builder": {
    "gc": {
      "defaultKeepStorage": "20GB",
      "enabled": true
    }
  }
}
```

**关于这两个镜像源**：本机实测 `hub.docker.com`、`registry-1.docker.io` 均**直连不通**。八个候选镜像站实测结果见下，只有列出的这两个可用：

```
docker.1panel.live        hello-world 清单 -> 200  可用
docker.1ms.run            hello-world 清单 -> 401  认证挑战，Docker 可处理
docker.nju.edu.cn         403                      不可用
docker.m.daocloud.io      502                      不可用
dockerproxy.com           超时
hub-mirror.c.163.com      超时
mirror.ccs.tencentyun.com 超时
dockerpull.org            超时
```

网上流传的加速器列表**大部分已经失效**，照抄会卡在拉取上。镜像站的可用性随时间变化，这份列表也不是永久有效的——失效时用同样的测试命令重测：`curl -s -o /dev/null -w "%{http_code}" https://<镜像站>/v2/library/hello-world/manifests/latest`。

点击 "Apply & Restart"。

- [x] **步骤 6：验证 Docker 可用且加速器生效**

运行：
```bash
docker run --rm hello-world
```
预期：输出 `Hello from Docker!`。

若拉取超时，说明加速器未生效——**不要继续**，先解决这一步，否则后面拉 ES 镜像（约 1GB）会失败。

- [x] **步骤 7：验证 Netty DNS 问题的规避前提**

运行：
```bash
grep -n "127.0.0.1" /c/Windows/System32/drivers/etc/hosts 2>/dev/null || echo "hosts 无 127.0.0.1 显式条目"
nslookup localhost 2>&1 | head -5
```
预期：`localhost` 能立即解析（不超时）。

**背景**：本机 Netty 自带 DNS 解析器会撞上 VMware 的 `192.168.168.2`（查询超时），冷解析要 20.9 秒。本项目所有中间件地址一律写 `127.0.0.1` 而非主机名，可完全绕开。此步只是确认前提成立。

- [x] **步骤 8：Commit**

本任务无文件产出，无需 commit。**但要在 `docs/superpowers/plans/` 之外记录**：若第 2、3 步改动过 BIOS 或 VMware 设置，写进 `docs/01-environment.md`（计划 5 会补齐该文件，此处先记在计划文件末尾的「实施记录」小节）。

---

## 任务 2：中间件编排（docker-compose.yml）

**文件：**
- 创建：`docker/.env`
- 创建：`docker/docker-compose.yml`
- 创建：`docker/seata/application.yml`
- 创建：`docker/logstash/pipeline/logstash.conf`
- 创建：`docker/filebeat/filebeat.yml`

**⚠ 执行顺序**：本任务的步骤 1–5 只写配置文件，**可以立即做**。步骤 6–9 是启动与验证，**必须在任务 3 完成之后**再执行——MySQL 的初始化脚本挂在 `docker/init-sql/` 上，那个目录由任务 3 创建。数据卷一旦以空目录初始化，再补 SQL 就得 `docker compose down -v` 重建，白等一次。

**用 profiles 分成两层**：核心中间件（7 个）默认启动；可观测栈（ELK + Prometheus 栈 + 3 个 exporter）放进 `observability` profile，**本计划不启动**——它约吃 4GB 内存，且真正的验证属于计划 4。这样本任务的完成标志不必等 ES 起来。

### 已核实的镜像 tag

| 组件 | tag | 备注 |
|---|---|---|
| MySQL | `mysql:8.4.11` | 8.4 线最高 |
| Redis | `redis:7.4.11` | 7.4 线最高 |
| Nacos | `nacos/nacos-server:v3.0.3` | **注意 tag 带 `v` 前缀** |
| Seata Server | `apache/seata-server:2.5.0.jdk17` | 用 `.jdk17` 变体：裸 `2.5.0` 里跑的是 JDK 8（实测 `Java 1.8.0_422`），而 Seata 2.x 官方要求 JDK 17。`seataio/seata-server` 是旧仓库，最高只到 2.0.0，**不要用** |
| Sentinel Dashboard | `bladex/sentinel-dashboard:1.8.9` | Docker Hub 上**没有官方镜像**，这是社区镜像 |
| Zipkin | `openzipkin/zipkin:3.6.1` | 3.x 线最高 |
| Kafka | `apache/kafka:4.3.1` | Kafka 4.0 起已移除 ZooKeeper，仅 KRaft |
| Elasticsearch / Kibana / Logstash / Filebeat | `8.19.23` | 8.x 线最高（8.20.0 尚不存在）。**必须用 `docker.elastic.co/` 前缀**，Docker Hub 上的 `library/elasticsearch` 是废弃的老镜像，只到 7.x |
| Prometheus | `prom/prometheus:v3.15.0` | 注意带 `v` |
| Grafana | `grafana/grafana:13.2.4` | |
| AlertManager | `prom/alertmanager:v0.34.1` | 注意带 `v` |
| kafka-exporter | `danielqsj/kafka-exporter:v1.10.0` | |
| mysqld-exporter | `prom/mysqld-exporter:v0.20.0` | |
| redis_exporter | `oliver006/redis_exporter:v1.93.0` | |

- [x] **步骤 1：编写 .env**

创建 `docker/.env`：

```dotenv
# 镜像 tag 集中管理，升级时只改这里
MYSQL_IMAGE=mysql:8.4.11
REDIS_IMAGE=redis:7.4.11
NACOS_IMAGE=nacos/nacos-server:v3.0.3
# 必须用 .jdk17 变体：裸 2.5.0 里是 JDK 8，Seata 2.x 控制台是 Boot 3 应用，起不来
SEATA_IMAGE=apache/seata-server:2.5.0.jdk17
SENTINEL_IMAGE=bladex/sentinel-dashboard:1.8.9
ZIPKIN_IMAGE=openzipkin/zipkin:3.6.1
KAFKA_IMAGE=apache/kafka:4.3.1
ES_IMAGE=docker.elastic.co/elasticsearch/elasticsearch:8.19.23
KIBANA_IMAGE=docker.elastic.co/kibana/kibana:8.19.23
LOGSTASH_IMAGE=docker.elastic.co/logstash/logstash:8.19.23
FILEBEAT_IMAGE=docker.elastic.co/beats/filebeat:8.19.23
PROMETHEUS_IMAGE=prom/prometheus:v3.15.0
GRAFANA_IMAGE=grafana/grafana:13.2.4
ALERTMANAGER_IMAGE=prom/alertmanager:v0.34.1

# 端口：MySQL 用 3307 —— 本机 3306 已被原生 MySQL 5.7 占用（PID 4660）
MYSQL_PORT=3307
REDIS_PORT=6379
NACOS_PORT=8848
NACOS_CONSOLE_PORT=8849
SEATA_PORT=8091
SENTINEL_PORT=8858
ZIPKIN_PORT=9411
KAFKA_PORT=9092

# 口令（仅本地开发，明文；规格 §14 明确不做生产级密钥管理）
MYSQL_ROOT_PASSWORD=root
NACOS_AUTH_TOKEN=SecretKey012345678901234567890123456789012345678901234567890123
```

- [x] **步骤 2：编写 docker-compose.yml**

创建 `docker/docker-compose.yml`：

```yaml
# 用法：
#   核心中间件        docker compose up -d
#   加上可观测栈      docker compose --profile observability up -d
#
# 所有宿主机侧端口一律绑定 127.0.0.1，不暴露到局域网。

name: ticket-cloud

services:

  # ==================== 核心中间件（默认启动） ====================

  mysql:
    image: ${MYSQL_IMAGE}
    container_name: tc-mysql
    environment:
      MYSQL_ROOT_PASSWORD: ${MYSQL_ROOT_PASSWORD}
      TZ: Asia/Shanghai
    command:
      - --character-set-server=utf8mb4
      - --collation-server=utf8mb4_general_ci
      - --default-time-zone=+08:00
    ports:
      - "127.0.0.1:${MYSQL_PORT}:3306"
    volumes:
      - mysql-data:/var/lib/mysql
      # 仅在数据卷为空时执行，按文件名顺序：01 → 07
      - ./init-sql:/docker-entrypoint-initdb.d:ro
    healthcheck:
      test: ["CMD", "mysqladmin", "ping", "-h", "127.0.0.1", "-p${MYSQL_ROOT_PASSWORD}"]
      interval: 10s
      timeout: 5s
      retries: 10
    restart: unless-stopped

  redis:
    image: ${REDIS_IMAGE}
    container_name: tc-redis
    command: ["redis-server", "--appendonly", "yes", "--requirepass", ""]
    ports:
      - "127.0.0.1:${REDIS_PORT}:6379"
    volumes:
      - redis-data:/data
    healthcheck:
      test: ["CMD", "redis-cli", "ping"]
      interval: 10s
      timeout: 3s
      retries: 5
    restart: unless-stopped

  nacos:
    image: ${NACOS_IMAGE}
    container_name: tc-nacos
    environment:
      MODE: standalone
      # Nacos 3.x：客户端鉴权默认关（保持默认），控制台鉴权默认开
      NACOS_AUTH_ENABLE: "false"
      # 必填。启动脚本会校验它非空且为 Base64 字符串，缺了直接 exit 255 崩溃重启。
      # 注意：.env 里的变量不会自动进容器，必须在 environment 块显式引用。
      NACOS_AUTH_TOKEN: ${NACOS_AUTH_TOKEN}
      JVM_XMS: 512m
      JVM_XMX: 512m
      TZ: Asia/Shanghai
    ports:
      # 8848 = server 主端口 + OpenAPI
      - "127.0.0.1:${NACOS_PORT}:8848"
      # 9848 = gRPC（2.x 起客户端走 gRPC，漏了这条服务注册会失败）
      - "127.0.0.1:9848:9848"
      # 控制台：Nacos 3.x 起独立在容器内 8080，与我们的 Gateway 冲突，故映射到宿主 8849
      - "127.0.0.1:${NACOS_CONSOLE_PORT}:8080"
    volumes:
      - nacos-data:/home/nacos/data
    restart: unless-stopped

  seata:
    image: ${SEATA_IMAGE}
    container_name: tc-seata
    depends_on:
      nacos:
        condition: service_started
    environment:
      SEATA_IP: 127.0.0.1
      TZ: Asia/Shanghai
    ports:
      # 只映射事务端口。镜像 EXPOSE 了 7091，但 Seata 2.5.0 的 ServerApplication 里
      # 【没有】内置 Web 控制台（2.x 已把控制台从 server 拆出），7091 上是空的，
      # 映射出去只会让人以为能打开界面。
      - "127.0.0.1:${SEATA_PORT}:8091"
    volumes:
      - ./seata/application.yml:/seata-server/resources/application.yml:ro
    restart: unless-stopped

  sentinel-dashboard:
    image: ${SENTINEL_IMAGE}
    container_name: tc-sentinel
    environment:
      JAVA_OPTS: "-Dserver.port=8858 -Dcsp.sentinel.dashboard.server=127.0.0.1:8858 -Dproject.name=sentinel-dashboard"
    ports:
      - "127.0.0.1:${SENTINEL_PORT}:8858"
    restart: unless-stopped

  zipkin:
    image: ${ZIPKIN_IMAGE}
    container_name: tc-zipkin
    environment:
      STORAGE_TYPE: mem
    ports:
      - "127.0.0.1:${ZIPKIN_PORT}:9411"
    restart: unless-stopped

  kafka:
    image: ${KAFKA_IMAGE}
    container_name: tc-kafka
    environment:
      # KRaft 单节点：broker 与 controller 同一进程，不需要 ZooKeeper
      KAFKA_NODE_ID: 1
      KAFKA_PROCESS_ROLES: broker,controller
      KAFKA_CONTROLLER_QUORUM_VOTERS: 1@kafka:9093
      KAFKA_LISTENERS: PLAINTEXT://:9092,CONTROLLER://:9093
      KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://127.0.0.1:9092
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT
      KAFKA_CONTROLLER_LISTENER_NAMES: CONTROLLER
      KAFKA_INTER_BROKER_LISTENER_NAME: PLAINTEXT
      # 单节点必须把副本因子设为 1，否则创建 topic 会卡在 ISR 不足
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1
      KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR: 1
      KAFKA_TRANSACTION_STATE_LOG_MIN_ISR: 1
      KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS: 0
      KAFKA_AUTO_CREATE_TOPICS_ENABLE: "true"
      TZ: Asia/Shanghai
    ports:
      - "127.0.0.1:${KAFKA_PORT}:9092"
    volumes:
      - kafka-data:/var/lib/kafka/data
    restart: unless-stopped

  # ==================== 可观测栈（--profile observability） ====================

  elasticsearch:
    image: ${ES_IMAGE}
    container_name: tc-elasticsearch
    profiles: [observability]
    environment:
      discovery.type: single-node
      # 本地学习环境关闭安全认证。生产必须开启并配 TLS —— 这里明确是简化
      xpack.security.enabled: "false"
      ES_JAVA_OPTS: "-Xms1g -Xmx1g"
      TZ: Asia/Shanghai
    ports:
      - "127.0.0.1:9200:9200"
    volumes:
      - es-data:/usr/share/elasticsearch/data
    healthcheck:
      test: ["CMD-SHELL", "curl -fs http://localhost:9200/_cluster/health || exit 1"]
      interval: 15s
      timeout: 10s
      retries: 20
    restart: unless-stopped

  kibana:
    image: ${KIBANA_IMAGE}
    container_name: tc-kibana
    profiles: [observability]
    depends_on:
      elasticsearch:
        condition: service_healthy
    environment:
      ELASTICSEARCH_HOSTS: http://elasticsearch:9200
      TZ: Asia/Shanghai
    ports:
      - "127.0.0.1:5601:5601"
    restart: unless-stopped

  logstash:
    image: ${LOGSTASH_IMAGE}
    container_name: tc-logstash
    profiles: [observability]
    depends_on:
      kafka:
        condition: service_started
      elasticsearch:
        condition: service_healthy
    environment:
      LS_JAVA_OPTS: "-Xms512m -Xmx512m"
      TZ: Asia/Shanghai
    volumes:
      - ./logstash/pipeline:/usr/share/logstash/pipeline:ro
    restart: unless-stopped

  filebeat:
    image: ${FILEBEAT_IMAGE}
    container_name: tc-filebeat
    profiles: [observability]
    depends_on:
      kafka:
        condition: service_started
    user: root
    volumes:
      - ./filebeat/filebeat.yml:/usr/share/filebeat/filebeat.yml:ro
      # 挂载宿主的 services/logs 目录（微服务在 IDE 里跑，日志写宿主机）
      - ../services-logs:/var/log/ticket:ro
    restart: unless-stopped

  prometheus:
    image: ${PROMETHEUS_IMAGE}
    container_name: tc-prometheus
    profiles: [observability]
    volumes:
      - ./prometheus/prometheus.yml:/etc/prometheus/prometheus.yml:ro
      - ./prometheus/alert-rules.yml:/etc/prometheus/alert-rules.yml:ro
    ports:
      - "127.0.0.1:9090:9090"
    restart: unless-stopped

  grafana:
    image: ${GRAFANA_IMAGE}
    container_name: tc-grafana
    profiles: [observability]
    environment:
      GF_SECURITY_ADMIN_PASSWORD: admin
      TZ: Asia/Shanghai
    ports:
      - "127.0.0.1:3000:3000"
    volumes:
      - grafana-data:/var/lib/grafana
    restart: unless-stopped

  alertmanager:
    image: ${ALERTMANAGER_IMAGE}
    container_name: tc-alertmanager
    profiles: [observability]
    volumes:
      - ./alertmanager/alertmanager.yml:/etc/alertmanager/alertmanager.yml:ro
    ports:
      - "127.0.0.1:9093:9093"
    restart: unless-stopped

  kafka-exporter:
    image: danielqsj/kafka-exporter:v1.10.0
    container_name: tc-kafka-exporter
    profiles: [observability]
    depends_on:
      kafka:
        condition: service_started
    command: ["--kafka.server=kafka:9092"]
    ports:
      - "127.0.0.1:9308:9308"
    restart: unless-stopped

  mysqld-exporter:
    image: prom/mysqld-exporter:v0.20.0
    container_name: tc-mysqld-exporter
    profiles: [observability]
    depends_on:
      mysql:
        condition: service_healthy
    command:
      - "--mysqld.address=mysql:3306"
      - "--mysqld.username=root"
    environment:
      MYSQLD_EXPORTER_PASSWORD: ${MYSQL_ROOT_PASSWORD}
    ports:
      - "127.0.0.1:9104:9104"
    restart: unless-stopped

  redis-exporter:
    image: oliver006/redis_exporter:v1.93.0
    container_name: tc-redis-exporter
    profiles: [observability]
    depends_on:
      redis:
        condition: service_healthy
    environment:
      REDIS_ADDR: redis://redis:6379
    ports:
      - "127.0.0.1:9121:9121"
    restart: unless-stopped

volumes:
  mysql-data:
  redis-data:
  nacos-data:
  kafka-data:
  es-data:
  grafana-data:
```

- [x] **步骤 3：编写 Seata 的 application.yml**

这个文件是**整个替换**镜像里的 `/seata-server/resources/application.yml`，所以镜像默认有的段一个都不能漏。

```bash
# 先把镜像的默认配置打出来做基底（这就是「整个替换」时最容易被忽略的一步）
docker run --rm --entrypoint cat apache/seata-server:2.5.0.jdk17 \
  /seata-server/resources/application.yml
```

创建 `docker/seata/application.yml`：

```yaml
# 以镜像自带默认值为基底，只改 seata.registry 一段。
server:
  port: 8091

spring:
  application:
    name: seata-server
  main:
    # 关键：Seata 2.5 服务端不是 Web 应用。
    # 漏了这行，Spring Boot 会按默认的 servlet Web 应用启动，然后在 classpath 上
    # 找不到 servlet 容器，报 "No qualifying bean of type 'ServletWebServerFactory' available"。
    # 那个报错完全指不向「配置文件漏了一行」，极易误判成依赖问题或 JDK 问题
    # （实测时我先换了一轮 .jdk17 镜像，方向是错的）。
    web-application-type: none

logging:
  config: classpath:logback-spring.xml
  file:
    path: ${log.home:${user.home}/logs/seata}
  extend:
    logstash-appender:
      enabled: false
      destination: 127.0.0.1:4560
    kafka-appender:
      enabled: false
      bootstrap-servers: 127.0.0.1:9092
      topic: logback_to_logstash
      producer:
        acks: 0
        linger-ms: 1000
        max-block-ms: 0
    metric-appender:
      enabled: false

seata:
  config:
    type: file
  registry:
    # 注册到 Nacos。server-addr 写 Compose 网络里的服务名 nacos，不是 127.0.0.1——
    # 容器里的 127.0.0.1 指的是容器自己，写错了会一直连不上且报错不直观。
    type: nacos
    nacos:
      application: seata-server
      server-addr: nacos:8848
      group: SEATA_GROUP
      namespace: ""
  store:
    # 本地学习环境用 file 模式，不额外起 db 模式所需的表
    mode: file
```

- [x] **步骤 4：编写 Logstash 与 Filebeat 配置**

创建 `docker/logstash/pipeline/logstash.conf`：

```ruby
input {
  kafka {
    bootstrap_servers => "kafka:9092"
    topics => ["ticket.logs"]
    group_id => "logstash-group"
    codec => json
  }
}

filter {
  # 日志已是 JSON，kafka input 的 json codec 已解好，这里只补时间戳
  date {
    match => ["[@timestamp]", "ISO8601"]
    target => "@timestamp"
  }
}

output {
  elasticsearch {
    hosts => ["http://elasticsearch:9200"]
    index => "ticket-logs-%{+YYYY.MM.dd}"
  }
}
```

创建 `docker/filebeat/filebeat.yml`：

```yaml
filebeat.inputs:
  - type: filestream
    id: ticket-app-logs
    paths:
      - /var/log/ticket/*.json
    parsers:
      - ndjson:
          target: ""
          add_error_key: true

output.kafka:
  hosts: ["kafka:9092"]
  topic: "ticket.logs"
  # 用 service 字段做分区键，保证同一服务的日志有序
  partition.hash:
    hash: ["service"]
    reachable_only: true

logging.level: info
```

- [x] **步骤 5：创建 prometheus 与 alertmanager 的占位配置**

计划 4 会写完整内容，此处先建最小可解析文件，否则 compose 启动会因挂载不存在的文件而失败。

创建 `docker/prometheus/prometheus.yml`：

```yaml
global:
  scrape_interval: 15s
  evaluation_interval: 15s

rule_files:
  - /etc/prometheus/alert-rules.yml

scrape_configs:
  - job_name: prometheus
    static_configs:
      - targets: ["127.0.0.1:9090"]
```

**注意 Prometheus 的配置字段是 `job_name`（下划线）而不是 `jobname`**——写成后者时 Prometheus 会直接启动失败并打印 `field jobname not found in type config.ScrapeConfig`，报错行号指向的是下一行，很容易看错位置。

创建 `docker/prometheus/alert-rules.yml`：

```yaml
groups: []
```

创建 `docker/alertmanager/alertmanager.yml`：

```yaml
route:
  receiver: default

receivers:
  - name: default
```

- [x] **步骤 6：启动核心中间件并逐个验证**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud/docker
docker compose up -d
```
预期：7 个容器启动。**首次启动需要拉镜像，视网络情况 5–20 分钟。**

查看状态：
```bash
docker compose ps
```
预期：全部 `Up`。`tc-mysql` 应为 `Up (healthy)`。

- [x] **步骤 7：逐个中间件做「能访问」验证**

```bash
# MySQL（注意是 3307）
docker exec tc-mysql mysql -uroot -proot -e "SELECT VERSION();"

# Redis
docker exec tc-redis redis-cli ping
# 预期 PONG

# Nacos server 主端口
curl -s -o /dev/null -w "nacos server: %{http_code}\n" http://127.0.0.1:8848/nacos/v3/console/health/readiness

# Nacos 控制台（宿主 8849）
curl -s -o /dev/null -w "nacos console: %{http_code}\n" http://127.0.0.1:8849/

# Seata：2.5.0 没有 Web 控制台，7091 上无服务。别用 curl 测它，会得到 000 让你误判。
# 改为验证事务端口从宿主可达：
timeout 5 bash -c 'cat < /dev/null > /dev/tcp/127.0.0.1/8091' && echo "seata 事务端口 8091: 可达" || echo "seata 事务端口 8091: 不可达"

# Sentinel Dashboard
curl -s -o /dev/null -w "sentinel: %{http_code}\n" http://127.0.0.1:8858/

# Zipkin
curl -s -o /dev/null -w "zipkin: %{http_code}\n" http://127.0.0.1:9411/

# Kafka：列出 topic
docker exec tc-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server 127.0.0.1:9092 --list
```

预期：全部返回 200 或 302；Kafka 输出为空列表（还没建 topic）。

**如果 Nacos 控制台打不开**：Nacos 3.x 控制台端口是这次最容易出错的一项（2.x 是 `8848/nacos`，3.x 改成了独立端口 8080）。先确认容器内到底监听什么端口：
```bash
docker exec tc-nacos netstat -tlnp 2>/dev/null || docker exec tc-nacos ss -tlnp
```
若容器内没有 8080 监听，说明该镜像版本的 console 端口与文档不符——把容器内的实际端口记入 `docs/14-troubleshooting.md`（计划 5 建该文件时补录），并相应地改 compose 的端口映射。

- [x] **步骤 8：初始化 Nacos 管理员密码**

Nacos 自 2.4.0 起**不再内置默认管理员密码**，不初始化的话所有管理 API 都返回 403。

**这个接口在 server 端口 8848 上，不是控制台的 8849**（已实测：在 8849 上会返回 `No static resource nacos/v3/auth/user/admin.`）：

```bash
curl -s -X POST "http://127.0.0.1:8848/nacos/v3/auth/user/admin" -d "password=nacos"
```
预期：`{"code":0,"message":"success","data":{"username":"nacos","password":"nacos"}}`

然后用它换取 token，验证管理 API 可用：
```bash
TOKEN=$(curl -s -X POST "http://127.0.0.1:8848/nacos/v3/auth/user/login" \
  -d "username=nacos&password=nacos" | sed -n 's/.*"accessToken":"\([^"]*\)".*/\1/p')

curl -s -H "accessToken: $TOKEN" \
  "http://127.0.0.1:8848/nacos/v3/admin/ns/service/list?namespaceId=public&groupName=SEATA_GROUP&pageNo=1&pageSize=20"
```
预期：能看到 `seata-server`，且 `healthyInstanceCount` 为 1——这说明 Seata 已成功注册到 Nacos。

**顺带记住 Nacos 3 的 API 版本变化**：`/nacos/v2/...` 的管理 API 已废弃（返回 410 Gone，提示改用 v3），路径统一在 `/nacos/v3/admin/ns/...` 下。

- [x] **步骤 9：Commit**

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add docker/
git commit -m "feat(infra): add docker compose stack for core middleware"
```

---

## 任务 3：数据库初始化

**文件：** 创建 `docker/init-sql/` 下的 7 个 SQL 文件

**执行顺序**：本任务**先于**任务 2 的步骤 6–9（启动 compose）。MySQL 容器只在数据卷为空时执行 `init-sql/`，顺序错了就得 `docker compose down -v` 重来。

**每个文件开头都写 `SET NAMES utf8mb4;`**：MySQL 客户端在容器里的默认字符集不一定是 utf8mb4，不写这句中文种子数据会变乱码。

**应用连接账号**：不用 root。建一个只有这 5 个库权限的 `ticket` 账号——最小权限是习惯问题，不是复杂度问题。

- [x] **步骤 1：编写 01-init-databases.sql**

创建 `docker/init-sql/01-init-databases.sql`：

```sql
SET NAMES utf8mb4;

-- 每个服务一个独立 schema。只有库真的分开了，Seata 的跨库事务才不是演戏。
CREATE DATABASE IF NOT EXISTS ticket_user    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS ticket_movie   DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS ticket_seat    DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS ticket_order   DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
CREATE DATABASE IF NOT EXISTS ticket_payment DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;

-- 应用账号：只授予这 5 个库的权限，不用 root 跑业务
CREATE USER IF NOT EXISTS 'ticket'@'%' IDENTIFIED BY 'ticket123';
GRANT ALL PRIVILEGES ON ticket_user.*    TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON ticket_movie.*   TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON ticket_seat.*    TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON ticket_order.*   TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON ticket_payment.* TO 'ticket'@'%';
FLUSH PRIVILEGES;
```

- [x] **步骤 2：编写 02-ticket-user.sql**

创建 `docker/init-sql/02-ticket-user.sql`：

```sql
SET NAMES utf8mb4;
USE ticket_user;

CREATE TABLE IF NOT EXISTS `user` (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  username   VARCHAR(64)  NOT NULL,
  password   VARCHAR(100) NOT NULL COMMENT 'BCrypt 哈希',
  nickname   VARCHAR(64),
  phone      VARCHAR(20),
  status     TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户';

CREATE TABLE IF NOT EXISTS account (
  id             BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id        BIGINT NOT NULL,
  balance        DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT '可用余额',
  frozen_balance DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT '冻结余额',
  version        INT NOT NULL DEFAULT 0 COMMENT '乐观锁',
  updated_at     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_user_id (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='账户余额';

-- ===== Seata AT 模式 undo_log（官方 2.5.0 DDL 原文） =====
-- 注意：undo_log 建在【业务库】上，Seata Server 自己的库不需要它。
-- 与 Seata 1.x 的结构完全相同，差异只有两处：字符集 utf8mb4（1.x 是 utf8），
-- 以及多一行 ix_log_created 索引。
DROP TABLE IF EXISTS `undo_log`;
CREATE TABLE `undo_log`
(
    `branch_id`     BIGINT       NOT NULL COMMENT 'branch transaction id',
    `xid`           VARCHAR(128) NOT NULL COMMENT 'global transaction id',
    `context`       VARCHAR(128) NOT NULL COMMENT 'undo_log context,such as serialization',
    `rollback_info` LONGBLOB     NOT NULL COMMENT 'rollback info',
    `log_status`    INT(11)      NOT NULL COMMENT '0:normal status,1:defense status',
    `log_created`   DATETIME(6)  NOT NULL COMMENT 'create datetime',
    `log_modified`  DATETIME(6)  NOT NULL COMMENT 'modify datetime',
    UNIQUE KEY `ux_undo_log` (`xid`, `branch_id`)
) ENGINE = InnoDB AUTO_INCREMENT = 1 DEFAULT CHARSET = utf8mb4 COMMENT ='AT transaction mode undo table';
ALTER TABLE `undo_log` ADD INDEX `ix_log_created` (`log_created`);
```

- [x] **步骤 3：编写 03-ticket-movie.sql**

创建 `docker/init-sql/03-ticket-movie.sql`：

```sql
SET NAMES utf8mb4;
USE ticket_movie;

CREATE TABLE IF NOT EXISTS movie (
  id           BIGINT PRIMARY KEY AUTO_INCREMENT,
  title        VARCHAR(128) NOT NULL,
  director     VARCHAR(64),
  actors       VARCHAR(255),
  duration_min INT,
  rating       DECIMAL(3,1),
  release_date DATE,
  status       TINYINT NOT NULL DEFAULT 1,
  KEY idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='影片';

CREATE TABLE IF NOT EXISTS cinema (
  id      BIGINT PRIMARY KEY AUTO_INCREMENT,
  name    VARCHAR(128) NOT NULL,
  city    VARCHAR(32),
  address VARCHAR(255)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='影院';

CREATE TABLE IF NOT EXISTS schedule (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  movie_id   BIGINT NOT NULL,
  cinema_id  BIGINT NOT NULL,
  hall_name  VARCHAR(64),
  start_time DATETIME NOT NULL,
  end_time   DATETIME NOT NULL,
  price      DECIMAL(10,2) NOT NULL,
  status     TINYINT NOT NULL DEFAULT 1,
  KEY idx_movie (movie_id),
  KEY idx_start_time (start_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='场次';

-- 本库是纯只读服务，不参与分布式事务，因此【没有】undo_log 表。
```

- [x] **步骤 4：编写 04-ticket-seat.sql**

创建 `docker/init-sql/04-ticket-seat.sql`：

```sql
SET NAMES utf8mb4;
USE ticket_seat;

CREATE TABLE IF NOT EXISTS seat (
  id             BIGINT PRIMARY KEY AUTO_INCREMENT,
  schedule_id    BIGINT NOT NULL,
  row_no         INT NOT NULL,
  col_no         INT NOT NULL,
  seat_type      TINYINT NOT NULL DEFAULT 0,
  status         TINYINT NOT NULL DEFAULT 0 COMMENT '0可售 1已锁 2已售',
  order_no       VARCHAR(32),
  lock_expire_at DATETIME COMMENT '占位审计记录，超时释放由 Redis TTL 驱动，不由本字段驱动',
  version        INT NOT NULL DEFAULT 0 COMMENT '乐观锁',
  UNIQUE KEY uk_schedule_seat (schedule_id, row_no, col_no),
  KEY idx_order_no (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='座位';

-- ===== Seata undo_log（与 02 文件内容一致，各业务库各建一份） =====
DROP TABLE IF EXISTS `undo_log`;
CREATE TABLE `undo_log`
(
    `branch_id`     BIGINT       NOT NULL COMMENT 'branch transaction id',
    `xid`           VARCHAR(128) NOT NULL COMMENT 'global transaction id',
    `context`       VARCHAR(128) NOT NULL COMMENT 'undo_log context,such as serialization',
    `rollback_info` LONGBLOB     NOT NULL COMMENT 'rollback info',
    `log_status`    INT(11)      NOT NULL COMMENT '0:normal status,1:defense status',
    `log_created`   DATETIME(6)  NOT NULL COMMENT 'create datetime',
    `log_modified`  DATETIME(6)  NOT NULL COMMENT 'modify datetime',
    UNIQUE KEY `ux_undo_log` (`xid`, `branch_id`)
) ENGINE = InnoDB AUTO_INCREMENT = 1 DEFAULT CHARSET = utf8mb4 COMMENT ='AT transaction mode undo table';
ALTER TABLE `undo_log` ADD INDEX `ix_log_created` (`log_created`);
```

- [x] **步骤 5：编写 05-ticket-order.sql**

创建 `docker/init-sql/05-ticket-order.sql`：

```sql
SET NAMES utf8mb4;
USE ticket_order;

CREATE TABLE IF NOT EXISTS `order` (
  id           BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no     VARCHAR(32) NOT NULL,
  user_id      BIGINT NOT NULL,
  schedule_id  BIGINT NOT NULL,
  seat_ids     VARCHAR(255) NOT NULL COMMENT 'JSON 数组',
  total_amount DECIMAL(10,2) NOT NULL,
  status       VARCHAR(24) NOT NULL COMMENT 'PENDING_PAYMENT/PAID/COMPLETED/CANCELLED/REFUNDED',
  expire_at    DATETIME NOT NULL,
  created_at   DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  paid_at      DATETIME,
  UNIQUE KEY uk_order_no (order_no),
  KEY idx_user (user_id),
  KEY idx_status_expire (status, expire_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单';

CREATE TABLE IF NOT EXISTS order_item (
  id       BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no VARCHAR(32) NOT NULL,
  seat_id  BIGINT NOT NULL,
  price    DECIMAL(10,2) NOT NULL,
  KEY idx_order_no (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单明细';

-- ===== Seata undo_log =====
DROP TABLE IF EXISTS `undo_log`;
CREATE TABLE `undo_log`
(
    `branch_id`     BIGINT       NOT NULL COMMENT 'branch transaction id',
    `xid`           VARCHAR(128) NOT NULL COMMENT 'global transaction id',
    `context`       VARCHAR(128) NOT NULL COMMENT 'undo_log context,such as serialization',
    `rollback_info` LONGBLOB     NOT NULL COMMENT 'rollback info',
    `log_status`    INT(11)      NOT NULL COMMENT '0:normal status,1:defense status',
    `log_created`   DATETIME(6)  NOT NULL COMMENT 'create datetime',
    `log_modified`  DATETIME(6)  NOT NULL COMMENT 'modify datetime',
    UNIQUE KEY `ux_undo_log` (`xid`, `branch_id`)
) ENGINE = InnoDB AUTO_INCREMENT = 1 DEFAULT CHARSET = utf8mb4 COMMENT ='AT transaction mode undo table';
ALTER TABLE `undo_log` ADD INDEX `ix_log_created` (`log_created`);
```

- [x] **步骤 6：编写 06-ticket-payment.sql**

创建 `docker/init-sql/06-ticket-payment.sql`：

```sql
SET NAMES utf8mb4;
USE ticket_payment;

CREATE TABLE IF NOT EXISTS payment (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  payment_no VARCHAR(32) NOT NULL,
  order_no   VARCHAR(32) NOT NULL,
  user_id    BIGINT NOT NULL,
  amount     DECIMAL(10,2) NOT NULL,
  channel    VARCHAR(24) COMMENT 'ALIPAY/WECHAT/MOCK',
  status     VARCHAR(16) NOT NULL COMMENT 'INIT/SUCCESS/FAILED',
  paid_at    DATETIME,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UNIQUE KEY uk_payment_no (payment_no),
  KEY idx_order_no (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='支付流水';

-- payment 不参与 Seata 全局事务（支付是外部渠道回调驱动的异步环节），因此【没有】undo_log 表。
```

- [x] **步骤 7：编写 07-seed-data.sql**

创建 `docker/init-sql/07-seed-data.sql`：

```sql
SET NAMES utf8mb4;

-- ==================== 用户与账户 ====================
-- 密码明文都是 123456。下面的哈希用 bcrypt(rounds=10) 生成并已用 checkpw 验证通过。
-- BCrypt 每次生成的盐不同，所以你自己算出来的哈希和这个不一样，但都能验证通过。
USE ticket_user;

INSERT INTO `user` (username, password, nickname, phone, status) VALUES
('alice', '$2a$10$/WxA33ghI9vvKtvxyjIUiOFZRk.jDDMcI2WJd.Mc1p3CUOADKrq86', '爱丽丝', '13800000001', 1),
('bob',   '$2a$10$/WxA33ghI9vvKtvxyjIUiOFZRk.jDDMcI2WJd.Mc1p3CUOADKrq86', '鲍勃',   '13800000002', 1);

INSERT INTO account (user_id, balance, frozen_balance, version)
SELECT id, 1000.00, 0.00, 0 FROM `user`;

-- ==================== 影片 / 影院 / 场次 ====================
USE ticket_movie;

INSERT INTO movie (id, title, director, actors, duration_min, rating, release_date, status) VALUES
(1, '星际穿越',   '克里斯托弗·诺兰', '马修·麦康纳,安妮·海瑟薇', 169, 9.4, '2014-11-12', 1),
(2, '让子弹飞',   '姜文',             '姜文,葛优,周润发',         132, 9.2, '2010-12-16', 1),
(3, '流浪地球2',  '郭帆',             '吴京,刘德华,李雪健',       173, 8.9, '2023-01-22', 1),
(4, '奥本海默',   '克里斯托弗·诺兰', '基里安·墨菲,艾米莉·布朗特',180, 8.8, '2023-08-30', 1);

INSERT INTO cinema (id, name, city, address) VALUES
(1, '万达影城（中关村店）', '北京', '海淀区中关村大街 1 号'),
(2, '横店影视城（西湖店）', '杭州', '西湖区文三路 100 号');

INSERT INTO schedule (id, movie_id, cinema_id, hall_name, start_time, end_time, price, status) VALUES
(1, 1, 1, '1 号厅', '2026-11-01 10:00:00', '2026-11-01 12:49:00', 45.00, 1),
(2, 1, 1, '2 号厅', '2026-11-01 14:00:00', '2026-11-01 16:49:00', 55.00, 1),
(3, 2, 1, '3 号厅', '2026-11-01 19:30:00', '2026-11-01 21:42:00', 40.00, 1),
(4, 3, 2, 'IMAX 厅', '2026-11-01 13:00:00', '2026-11-01 15:53:00', 88.00, 1),
(5, 3, 2, 'IMAX 厅', '2026-11-01 20:00:00', '2026-11-01 22:53:00', 98.00, 1),
(6, 4, 2, '4 号厅', '2026-11-02 10:30:00', '2026-11-02 13:30:00', 60.00, 1),
(7, 4, 2, '5 号厅', '2026-11-02 16:00:00', '2026-11-02 19:00:00', 65.00, 1),
(8, 2, 1, '1 号厅', '2026-11-02 21:00:00', '2026-11-02 23:12:00', 38.00, 1);

-- ==================== 座位 ====================
-- 每个场次 6 排 × 8 座 = 48 个，共 384 个。
-- 用递归 CTE 生成，避免手写 384 行。
USE ticket_seat;

INSERT INTO seat (schedule_id, row_no, col_no, seat_type, status)
WITH RECURSIVE rows_n AS (
  SELECT 1 AS n UNION ALL SELECT n + 1 FROM rows_n WHERE n < 6
),
cols_n AS (
  SELECT 1 AS n UNION ALL SELECT n + 1 FROM cols_n WHERE n < 8
)
SELECT s.id, r.n, c.n, 0, 0
FROM ticket_movie.schedule s   -- 必须写库名全限定：当前 USE 的是 ticket_seat
CROSS JOIN rows_n r
CROSS JOIN cols_n c;
```

**注意 `FROM ticket_movie.schedule` 这个全限定名不能省**。当前 `USE` 的是 `ticket_seat`，写成裸的 `schedule` 会报 `Table 'ticket_seat.schedule' doesn't exist`——MySQL 不会跨 schema 自动找表。

- [x] **步骤 8：验证建库结果**

**先完成任务 2 的步骤 6**（启动 compose），然后运行：

```bash
cd /c/java/workspace/AICoding/ticket_cloud/docker

# 5 个库都在
docker exec tc-mysql mysql -uroot -proot -e "SHOW DATABASES LIKE 'ticket%';"

# 每库表数量：user=3、movie=3、seat=2、order=3、payment=1
docker exec tc-mysql mysql -uroot -proot -e "
SELECT 'ticket_user' db, COUNT(*) tables FROM information_schema.tables WHERE table_schema='ticket_user'
UNION ALL SELECT 'ticket_movie',   COUNT(*) FROM information_schema.tables WHERE table_schema='ticket_movie'
UNION ALL SELECT 'ticket_seat',    COUNT(*) FROM information_schema.tables WHERE table_schema='ticket_seat'
UNION ALL SELECT 'ticket_order',   COUNT(*) FROM information_schema.tables WHERE table_schema='ticket_order'
UNION ALL SELECT 'ticket_payment', COUNT(*) FROM information_schema.tables WHERE table_schema='ticket_payment';"

# 种子数据：2 用户 / 4 影片 / 2 影院 / 8 场次 / 384 座位
docker exec tc-mysql mysql -uroot -proot -e "
SELECT (SELECT COUNT(*) FROM ticket_user.\`user\`)    AS users,
       (SELECT COUNT(*) FROM ticket_movie.movie)      AS movies,
       (SELECT COUNT(*) FROM ticket_movie.cinema)     AS cinemas,
       (SELECT COUNT(*) FROM ticket_movie.schedule)   AS schedules,
       (SELECT COUNT(*) FROM ticket_seat.seat)        AS seats;"

# 中文没乱码 —— 必须带 --default-character-set=utf8mb4
docker exec tc-mysql mysql --default-character-set=utf8mb4 -uroot -proot \
  -e "SELECT title, director FROM ticket_movie.movie LIMIT 2;"

# 应用账号能连（不是 root）
docker exec tc-mysql mysql -uticket -pticket123 -e "SELECT COUNT(*) FROM ticket_seat.seat;"
```

预期：5 个库；表数 3/3/2/3/1；`users=2, movies=4, cinemas=2, schedules=8, seats=384`；中文正常显示；`ticket` 账号能查到 384。

**如果中文显示为 `????`，先别急着改 SQL。** 分两种情况：

- **查询端问题（最常见）**：`docker exec ... mysql` 默认把 `character_set_results` 设成 latin1，中文会被转成 `?`。加 `--default-character-set=utf8mb4` 就正常了。**这不代表数据坏了。**
- **存储端问题**：如果加了参数还是乱码，才说明 `SET NAMES utf8mb4;` 没生效或文件存成了 GBK。

**区分两者的可靠办法**是直接看存储的字节：
```bash
docker exec tc-mysql mysql --default-character-set=utf8mb4 -uroot -proot -N \
  -e "SELECT HEX(title) FROM ticket_movie.movie WHERE id=1;"
```
预期 `E6989FE99985E7A9BFE8B68A`（「星际穿越」的标准 UTF-8 编码）。只要字节对，数据就是好的，问题一定在查询端。

**如果数据卷已被空初始化过**（比如先跑了 compose 才写 SQL），必须重建：
```bash
docker compose down -v && docker compose up -d
```

- [x] **步骤 9：Commit**

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add docker/init-sql/
git commit -m "feat(infra): add schema init scripts and seed data"
```

---

## 任务 4：聚合父 POM

**文件：**
- 创建：`pom.xml`
- 创建：`.gitignore`

- [x] **步骤 1：先写一个必然失败的验证**

创建 `pom.xml` 之前，运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -q -DskipTests compile
```
预期：FAIL，报错 `The goal you specified requires a project to execute but there is no POM in this directory`。

这一步确认了「测试会失败」，是 TDD 的 RED 阶段——Maven 项目的「测试」就是能否解析依赖并编译。

- [x] **步骤 2：编写父 POM**

创建 `ticket_cloud/pom.xml`：

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>

  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.5.16</version>
    <relativePath/>
  </parent>

  <groupId>com.ticketcloud</groupId>
  <artifactId>ticket-cloud</artifactId>
  <version>1.0.0-SNAPSHOT</version>
  <packaging>pom</packaging>
  <name>ticket-cloud</name>
  <description>在线选座购票微服务 —— 学习用生产级实践</description>

  <modules>
    <module>ticket-common</module>
  </modules>

  <properties>
    <java.version>17</java.version>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
    <!-- 版本在《已核实的版本矩阵》中逐个核实过，改动前先重新核实 -->
    <spring-cloud.version>2025.0.3</spring-cloud.version>
    <spring-cloud-alibaba.version>2025.0.0.0</spring-cloud-alibaba.version>
    <mybatis-plus.version>3.5.17</mybatis-plus.version>
    <jjwt.version>0.13.0</jjwt.version>
  </properties>

  <dependencyManagement>
    <dependencies>
      <!-- 顺序：先 Spring Cloud，再 SCA。SCA 的 BOM 会覆盖同名 artifact 的版本，
           后导入者优先，因此必须让 SCA 排在后面。 -->
      <dependency>
        <groupId>org.springframework.cloud</groupId>
        <artifactId>spring-cloud-dependencies</artifactId>
        <version>${spring-cloud.version}</version>
        <type>pom</type>
        <scope>import</scope>
      </dependency>
      <dependency>
        <groupId>com.alibaba.cloud</groupId>
        <artifactId>spring-cloud-alibaba-dependencies</artifactId>
        <version>${spring-cloud-alibaba.version}</version>
        <type>pom</type>
        <scope>import</scope>
      </dependency>

      <dependency>
        <groupId>com.baomidou</groupId>
        <artifactId>mybatis-plus-spring-boot3-starter</artifactId>
        <version>${mybatis-plus.version}</version>
      </dependency>
      <!-- 3.5.9 起分页插件拆为独立模块，PaginationInnerInterceptor 依赖它。
           缺了它分页会在运行期报 ClassNotFoundException。 -->
      <dependency>
        <groupId>com.baomidou</groupId>
        <artifactId>mybatis-plus-jsqlparser</artifactId>
        <version>${mybatis-plus.version}</version>
      </dependency>

      <!-- Redisson 3.52.0 —— 刻意不用当前 release（4.8.0）。
           3.52.0 的 starter 携带 redisson-spring-data-35（对位 Boot 3.5）；
           4.8.0 携带 redisson-spring-data-41（对位 Boot 4.1），在本项目上
           RedisConnectionFactory 自动装配会失败。详见「坐标陷阱 4」。
           已实测：starter 引入 spring-boot-starter-data-redis 时已排除 jedis 与 lettuce-core，
           因此不需要额外 exclusion。 -->
      <dependency>
        <groupId>org.redisson</groupId>
        <artifactId>redisson-spring-boot-starter</artifactId>
        <version>3.52.0</version>
      </dependency>

      <dependency>
        <groupId>io.jsonwebtoken</groupId>
        <artifactId>jjwt-api</artifactId>
        <version>${jjwt.version}</version>
      </dependency>
      <dependency>
        <groupId>io.jsonwebtoken</groupId>
        <artifactId>jjwt-impl</artifactId>
        <version>${jjwt.version}</version>
      </dependency>
      <dependency>
        <groupId>io.jsonwebtoken</groupId>
        <artifactId>jjwt-jackson</artifactId>
        <version>${jjwt.version}</version>
      </dependency>
    </dependencies>
  </dependencyManagement>

  <build>
    <pluginManagement>
      <plugins>
        <plugin>
          <groupId>org.springframework.boot</groupId>
          <artifactId>spring-boot-maven-plugin</artifactId>
          <configuration>
            <!-- 关闭 repackage 之外无额外配置；各服务模块自行声明本插件。
                 不在这里写 file.encoding —— 本机 JVM 与控制台都是 GBK，
                 强行改成 UTF-8 只会让本来「显示乱码但内容正确」的日志变成真的乱码。 -->
          </configuration>
        </plugin>
      </plugins>
    </pluginManagement>
  </build>
</project>
```

- [x] **步骤 3：其余服务模块的依赖在各自计划中声明**

本计划只加 `ticket-common` 一个模块。后续每个服务模块在自己的计划里往 `<modules>` 追加，**不要**提前占位空目录——Maven 会因找不到 `pom.xml` 而报错。

- [x] **步骤 4：编写 .gitignore**

创建 `ticket_cloud/.gitignore`：

```gitignore
target/
logs/
*.log
.idea/
*.iml
.vscode/
docker/data/
docker/volumes/
```

- [x] **步骤 5：运行验证**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -q -DskipTests validate
```
预期：PASS，无输出。若报「Non-resolvable import POM」，说明版本号写错或网络不通，不要继续。

- [x] **步骤 6：验证 Redisson 版本装对了、且没带入多余的 Redis 客户端**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-common dependency:tree -Dincludes=org.redisson:redisson-spring-data-*,io.lettuce:lettuce-core,redis.clients:jedis
```
预期：
- 出现 `org.redisson:redisson-spring-data-35:3.52.0` ← **必须是 `-35`**，出现 `-40`/`-41` 说明 Redisson 版本选错（见坐标陷阱 4）
- **不出现** `io.lettuce:lettuce-core` 和 `redis.clients:jedis` ← 已实测 starter 自身就排除了这两个

若 Lettuce 或 Jedis 意外出现，在父 POM 的 Redisson 依赖上加 `<exclusion>`。**但在确认出现之前不要预先加**——Redisson 的 `spring-data` 适配模块与 starter 是配套的，盲目排除会破坏 `RedissonConnectionFactory` 的自动装配，症状是启动时报找不到 `RedisConnectionFactory`。

- [x] **步骤 7：Commit**

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add pom.xml .gitignore
git commit -m "build: add aggregate parent POM with locked dependency versions"
```

---

## 任务 5：ticket-common 公共模块

**文件：**
- 创建：`ticket-common/pom.xml`
- 创建：`ticket-common/src/main/java/com/ticketcloud/common/result/ResultCode.java`
- 创建：`ticket-common/src/main/java/com/ticketcloud/common/result/Result.java`
- 创建：`ticket-common/src/main/java/com/ticketcloud/common/exception/BusinessException.java`
- 创建：`ticket-common/src/main/java/com/ticketcloud/common/exception/GlobalExceptionHandler.java`
- 创建：`ticket-common/src/main/java/com/ticketcloud/common/context/UserContext.java`
- 创建：`ticket-common/src/main/java/com/ticketcloud/common/feign/FeignTraceInterceptor.java`
- 创建：`ticket-common/src/main/java/com/ticketcloud/common/feign/TicketFeignAutoConfiguration.java`
- 创建：`ticket-common/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`
- 创建：`ticket-common/src/main/resources/logback-spring.xml`
- 测试：`ticket-common/src/test/java/com/ticketcloud/common/result/ResultTest.java`
- 测试：`ticket-common/src/test/java/com/ticketcloud/common/exception/GlobalExceptionHandlerTest.java`

**分段顺序（POM 必须在最前）**：5.1 POM → 5.2 Result → 5.3 异常 → 5.4 身份与链路透传 → 5.5 JSON 日志。5.1 是后面每一步编译的前提，**不要跳步**。

### 5.1 ticket-common 的 POM

- [x] **步骤 1：编写 pom.xml**

创建 `ticket-common/pom.xml`：

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>

  <parent>
    <groupId>com.ticketcloud</groupId>
    <artifactId>ticket-cloud</artifactId>
    <version>1.0.0-SNAPSHOT</version>
  </parent>

  <artifactId>ticket-common</artifactId>
  <name>ticket-common</name>
  <description>跨服务复用的响应体、异常、身份透传与日志配置</description>

  <dependencies>
    <!-- ============ 以下三个依赖必须是 optional ============
         ticket-gateway 依赖本模块，而 Gateway 是 WebFlux 栈。
         spring-boot-starter-web 一旦传递进 Gateway，Tomcat 会被拉起，
         WebFlux 自动配置让位，Gateway 起不来且报错不指向真正原因。
         optional 依赖（看断言，或者看依赖树）不传递，是本模块的编译期需求，不是使用方的。 -->
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-web</artifactId>
      <optional>true</optional>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-validation</artifactId>
      <optional>true</optional>
    </dependency>
    <dependency>
      <groupId>org.springframework.cloud</groupId>
      <artifactId>spring-cloud-starter-openfeign</artifactId>
      <optional>true</optional>
    </dependency>

    <!-- 日志格式：所有服务共同需求，不 optional -->
    <dependency>
      <groupId>net.logstash.logback</groupId>
      <artifactId>logstash-logback-encoder</artifactId>
      <version>9.0</version>
    </dependency>

    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-test</artifactId>
      <scope>test</scope>
    </dependency>
  </dependencies>

  <!-- 刻意不声明 spring-boot-maven-plugin：
       本模块是库，不是可执行 jar。声明了会生成无法被依赖的 repackaged jar。 -->
</project>
```

- [x] **步骤 2：验证 optional 依赖确实不传递**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-common dependency:tree -Dincludes=org.springframework.boot:spring-boot-starter-web
```
预期：输出中 `spring-boot-starter-web` 显示为 `(optional)`，且**不会**出现在将来的 gateway 依赖树里。

这是任务 4「坐标陷阱 3」的验证——**这条不通过，Gateway 一定会挂**。

- [x] **步骤 3：全量构建验证**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -q clean install
```
预期：PASS，所有测试绿。

- [ ] ~~**步骤 4：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-common/pom.xml
git commit -m "build(common): declare web deps as optional to keep WebFlux consumers clean"
```

---

### 5.2 统一响应 Result

- [x] **步骤 1：编写失败的测试**

创建 `ticket-common/src/test/java/com/ticketcloud/common/result/ResultTest.java`：

```java
package com.ticketcloud.common.result;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ResultTest {

    @Test
    void success_carries_data_and_code_200() {
        Result<String> r = Result.success("hello");
        assertEquals(200, r.getCode());
        assertEquals("hello", r.getData());
        assertTrue(r.isSuccess());
    }

    @Test
    void success_without_data_still_code_200() {
        Result<Void> r = Result.success();
        assertEquals(200, r.getCode());
        assertNull(r.getData());
    }

    @Test
    void error_uses_enum_code_and_message() {
        Result<Void> r = Result.error(ResultCode.INSUFFICIENT_BALANCE);
        assertEquals(400, r.getCode());
        assertEquals("余额不足", r.getMessage());
        assertFalse(r.isSuccess());
    }

    @Test
    void error_with_custom_message_overrides_enum_message() {
        Result<Void> r = Result.error(ResultCode.INSUFFICIENT_BALANCE, "余额还差 30 元");
        assertEquals(400, r.getCode());
        assertEquals("余额还差 30 元", r.getMessage());
    }

    @Test
    void business_exception_is_not_a_success_code() {
        assertNotEquals(ResultCode.BUSINESS_ERROR.getCode(), ResultCode.SUCCESS.getCode());
    }
}
```

- [x] **步骤 2：运行测试验证失败**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-common test -Dtest=ResultTest
```
预期：FAIL，编译错误 `找不到符号: 类 Result`。

- [x] **步骤 3：编写最少实现代码**

创建 `ResultCode.java`：

```java
package com.ticketcloud.common.result;

public enum ResultCode {
    SUCCESS(200, "操作成功"),
    BAD_REQUEST(400, "请求参数有误"),
    UNAUTHORIZED(401, "未登录或登录已过期"),
    FORBIDDEN(403, "没有权限"),
    NOT_FOUND(404, "资源不存在"),
    SEAT_OCCUPIED(409, "座位已被占用"),
    INSUFFICIENT_BALANCE(400, "余额不足"),
    BUSINESS_ERROR(500, "业务处理失败"),
    SYSTEM_ERROR(500, "系统繁忙，请稍后重试");

    private final int code;
    private final String message;

    ResultCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int getCode() { return code; }
    public String getMessage() { return message; }
}
```

创建 `Result.java`：

```java
package com.ticketcloud.common.result;

/**
 * 全部 HTTP 接口的统一响应体。SSE 端点是唯一例外（见规格 5.2）。
 */
public class Result<T> {

    private int code;
    private String message;
    private T data;

    public Result() {}

    private Result(int code, String message, T data) {
        this.code = code;
        this.message = message;
        this.data = data;
    }

    public static <T> Result<T> success() {
        return new Result<>(ResultCode.SUCCESS.getCode(), ResultCode.SUCCESS.getMessage(), null);
    }

    public static <T> Result<T> success(T data) {
        return new Result<>(ResultCode.SUCCESS.getCode(), ResultCode.SUCCESS.getMessage(), data);
    }

    public static <T> Result<T> error(ResultCode rc) {
        return new Result<>(rc.getCode(), rc.getMessage(), null);
    }

    public static <T> Result<T> error(ResultCode rc, String message) {
        return new Result<>(rc.getCode(), message, null);
    }

    public boolean isSuccess() {
        return this.code == ResultCode.SUCCESS.getCode();
    }

    public int getCode() { return code; }
    public void setCode(int code) { this.code = code; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public T getData() { return data; }
    public void setData(T data) { this.data = data; }
}
```

**注意**：这个类刻意不依赖 Jackson 的注解——`GlobalExceptionHandler` 返回它时由 Spring 序列化，加注解会把 common 和具体 JSON 库绑死。

- [x] **步骤 4：运行测试验证通过**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-common test -Dtest=ResultTest
```
预期：PASS，5 个测试全绿。

- [ ] ~~**步骤 5：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-common/
git commit -m "feat(common): add unified Result and ResultCode"
```

### 5.3 业务异常与全局异常处理

- [x] **步骤 1：编写失败的测试**

创建 `ticket-common/src/test/java/com/ticketcloud/common/exception/GlobalExceptionHandlerTest.java`：

```java
package com.ticketcloud.common.exception;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void business_exception_maps_to_its_own_code_and_message() {
        Result<Void> r = handler.handleBusiness(new BusinessException(ResultCode.SEAT_OCCUPIED));
        assertEquals(409, r.getCode());
        assertEquals("座位已被占用", r.getMessage());
    }

    @Test
    void business_exception_with_custom_message() {
        Result<Void> r = handler.handleBusiness(new BusinessException(ResultCode.BAD_REQUEST, "座位号超出范围"));
        assertEquals(400, r.getCode());
        assertEquals("座位号超出范围", r.getMessage());
    }

    @Test
    void unknown_exception_degrades_to_system_error_without_leaking_detail() {
        Result<Void> r = handler.handleUnknown(new RuntimeException("数据库连接串泄露风险"));
        assertEquals(500, r.getCode());
        // 内部细节绝不能回传给调用方
        assertFalse(r.getMessage().contains("数据库连接串"));
        assertEquals(ResultCode.SYSTEM_ERROR.getMessage(), r.getMessage());
    }
}
```

- [x] **步骤 2：运行测试验证失败**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-common test -Dtest=GlobalExceptionHandlerTest
```
预期：FAIL，编译错误 `找不到符号: 类 BusinessException`。

- [x] **步骤 3：编写最少实现代码**

创建 `BusinessException.java`：

```java
package com.ticketcloud.common.exception;

import com.ticketcloud.common.result.ResultCode;

/**
 * 可直接展示给用户的业务异常。message 会被原样回传，不要放内部细节。
 */
public class BusinessException extends RuntimeException {

    private final ResultCode resultCode;

    public BusinessException(ResultCode resultCode) {
        super(resultCode.getMessage());
        this.resultCode = resultCode;
    }

    public BusinessException(ResultCode resultCode, String message) {
        super(message);
        this.resultCode = resultCode;
    }

    public ResultCode getResultCode() { return resultCode; }
}
```

创建 `GlobalExceptionHandler.java`：

```java
package com.ticketcloud.common.exception;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常兜底。只在 Servlet 栈的服务中生效；
 * ticket-gateway 是 WebFlux 栈，不使用本类。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public Result<Void> handleBusiness(BusinessException e) {
        // 业务异常是预期内的，记 WARN 不记 ERROR，且不打堆栈
        log.warn("业务异常: {}", e.getMessage());
        return Result.error(e.getResultCode(), e.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public Result<Void> handleUnknown(Exception e) {
        // 未知异常必须打全堆栈，但返回给用户的只有一句通用文案
        log.error("未处理异常", e);
        return Result.error(ResultCode.SYSTEM_ERROR);
    }
}
```

- [x] **步骤 4：运行测试验证通过**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-common test -Dtest=GlobalExceptionHandlerTest
```
预期：PASS，3 个测试全绿。

- [ ] ~~**步骤 5：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-common/
git commit -m "feat(common): add BusinessException and global exception handler"
```

### 5.4 身份与链路透传

- [x] **步骤 1：编写 UserContext**

创建 `context/UserContext.java`：

```java
package com.ticketcloud.common.context;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 下游服务获取当前用户身份的唯一入口。
 *
 * 身份由 ticket-gateway 解析 JWT 后写入 X-User-Id 请求头。
 * 下游服务【不要】自己解析 token —— 网关已经做过，重复做只会带来不一致。
 */
public final class UserContext {

    public static final String USER_ID_HEADER = "X-User-Id";

    private UserContext() {}

    public static Long requireUserId(HttpServletRequest request) {
        String v = request.getHeader(USER_ID_HEADER);
        if (v == null || v.isBlank()) {
            // 走到这里说明请求没经过网关，或网关的白名单配错了
            throw new BusinessException(ResultCode.UNAUTHORIZED, "缺少用户身份，请重新登录");
        }
        try {
            return Long.valueOf(v);
        } catch (NumberFormatException e) {
            throw new BusinessException(ResultCode.UNAUTHORIZED, "用户身份格式非法");
        }
    }
}
```

- [x] **步骤 2：编写 FeignTraceInterceptor**

创建 `feign/FeignTraceInterceptor.java`：

```java
package com.ticketcloud.common.feign;

import com.ticketcloud.common.context.UserContext;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.MDC;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 把当前请求的身份与链路信息透传给下游服务。
 *
 * 没有它，userId 会在第一次 Feign 调用处丢掉，下游一律 401 —— 这是最容易踩的一脚。
 */
public class FeignTraceInterceptor implements RequestInterceptor {

    private static final String MDC_TRACE_ID = "traceId";

    @Override
    public void apply(RequestTemplate template) {
        ServletRequestAttributes attrs =
                (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
        if (attrs != null) {
            HttpServletRequest request = attrs.getRequest();
            String userId = request.getHeader(UserContext.USER_ID_HEADER);
            if (userId != null && !userId.isBlank()) {
                template.header(UserContext.USER_ID_HEADER, userId);
            }
        }
        // traceId 由 Micrometer Tracing 写入 MDC；计划 3 接入后此处自动生效
        String traceId = MDC.get(MDC_TRACE_ID);
        if (traceId != null && !traceId.isBlank()) {
            template.header("X-Trace-Id", traceId);
        }
    }
}
```

- [x] **步骤 3：注册拦截器的自动配置**

创建 `feign/TicketFeignAutoConfiguration.java`：

```java
package com.ticketcloud.common.feign;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import feign.RequestInterceptor;

/**
 * 只在使用方引入了 Feign 时才生效。
 * 条件装配保证了 Gateway（WebFlux、无 Feign）不会因缺少 feign 类而启动失败。
 */
@AutoConfiguration
@ConditionalOnClass(RequestInterceptor.class)
public class TicketFeignAutoConfiguration {

    @Bean
    public FeignTraceInterceptor feignTraceInterceptor() {
        return new FeignTraceInterceptor();
    }
}
```

创建 `ticket-common/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`：

```
com.ticketcloud.common.feign.TicketFeignAutoConfiguration
```

- [x] **步骤 4：运行验证**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-common -q -DskipTests compile
```
预期：PASS，无输出。

- [ ] ~~**步骤 5：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-common/
git commit -m "feat(common): add user context and Feign trace propagation"
```

### 5.5 JSON 日志配置

- [x] **步骤 1：编写 logback-spring.xml**

创建 `ticket-common/src/main/resources/logback-spring.xml`：

```xml
<?xml version="1.0" encoding="UTF-8"?>
<configuration>
  <springProperty scope="context" name="APP_NAME" source="spring.application.name" defaultValue="unknown"/>

  <!-- 控制台：人类可读。注意 JVM 与终端都是 GBK，
       这里的中文在 Git Bash 里显示为乱码是【读取方按 UTF-8 解 GBK 字节】造成的，
       应用本身没错，不要改 charset。 -->
  <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
    <encoder>
      <pattern>%d{HH:mm:ss.SSS} %-5level [%X{traceId:-}] %logger{36} - %msg%n</pattern>
    </encoder>
  </appender>

  <!-- 文件：JSON 结构化，供 Filebeat 采集（计划 4 接入） -->
  <appender name="JSON_FILE" class="ch.qos.logback.core.rolling.RollingFileAppender">
    <file>logs/${APP_NAME}.json</file>
    <rollingPolicy class="ch.qos.logback.core.rolling.SizeAndTimeBasedRollingPolicy">
      <fileNamePattern>logs/${APP_NAME}.%d{yyyy-MM-dd}.%i.json</fileNamePattern>
      <maxFileSize>100MB</maxFileSize>
      <maxHistory>7</maxHistory>
    </rollingPolicy>
    <encoder class="net.logstash.logback.encoder.LogstashEncoder">
      <includeMdcKeyName>traceId</includeMdcKeyName>
      <includeMdcKeyName>spanId</includeMdcKeyName>
      <customFields>{"service":"${APP_NAME}"}</customFields>
    </encoder>
  </appender>

  <root level="INFO">
    <appender-ref ref="CONSOLE"/>
    <appender-ref ref="JSON_FILE"/>
  </root>
</configuration>
```

- [x] **步骤 2：确认 encoder 依赖已在 POM 中（5.1 已写入）**

5.1 的 `ticket-common/pom.xml` 已经包含这个依赖，此处只做核对，**不要重复添加**：

```bash
grep -A3 "logstash-logback-encoder" /c/java/workspace/AICoding/ticket_cloud/ticket-common/pom.xml
```
预期：版本为 `9.0`，且**没有** `<optional>true</optional>`（日志格式是所有服务的共同需求，必须传递下去）。

- [x] **步骤 3：验证模块可构建**

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-common -q -DskipTests install
```
预期：PASS。

**logs/ 目录里真正产出 JSON 的验证放到计划 2**——需要有一个能启动的 Spring Boot 应用才有日志可产，本模块是库，自己跑不起来。此处只确认依赖能解析、模块能构建。

- [ ] ~~**步骤 4：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-common/
git commit -m "feat(common): add JSON logback config with traceId"
```

## 实施记录

**任务 1 于 2026-10-16 完成。**

| 项 | 结果 |
|---|---|
| WSL2 | 已有 `Ubuntu` 与 `docker-desktop` 两个发行版，均为 VERSION 2 |
| Docker Desktop | 29.8.2，引擎运行中 |
| 镜像加速器 | `docker.1panel.live` + `docker.1ms.run` |
| 拉取验证 | `docker run --rm hello-world` 通过 |
| `localhost` 解析 | 46ms（无 DNS 卡顿） |

**镜像源实测结论**（六个候选里只有前两个可用，其余全部失效）：

```
docker.1panel.live        hello-world 清单 -> 200  可用
docker.1ms.run            hello-world 清单 -> 401  认证挑战，Docker 可处理
docker.nju.edu.cn         hello-world 清单 -> 403  不可用
docker.m.daocloud.io      hello-world 清单 -> 502  不可用
dockerpull.org            超时
hub-mirror.c.163.com      超时
mirror.ccs.tencentyun.com 超时
dockerproxy.com           超时
```

**WSL 侧的一个已知问题（不影响本项目）**：Ubuntu 发行版里 `/root/.docker/config.json` 的 `credsStore` 被写成 `"desktop.exe"`，导致在 WSL 内执行 `docker run` 报 `docker-credential-desktop.exe: Invalid argument`。修复方式是 `echo '{}' > /root/.docker/config.json`。

本项目**统一在 Windows 侧（Git Bash + IDEA）操作**，不使用 WSL 终端，因此该问题不阻塞。记录在此以免将来重新踩。


### 任务 2 与任务 3 于 2026-10-16 完成

7 个核心中间件全部 Up，5 个库与种子数据全部核对通过。**过程中踩了 4 个坑，都已修回计划**：

| # | 现象 | 根因 | 修法 |
|---|---|---|---|
| 1 | `tc-nacos` 崩溃重启 (255) | 启动脚本要求 `NACOS_AUTH_TOKEN`、`NACOS_AUTH_IDENTITY_KEY`、`NACOS_AUTH_IDENTITY_VALUE` 三个都非空；且**一次只报一个**，补完 token 才报 key | 三个都写进 compose 的 `environment`。注意 `.env` 只是给 `${}` 做替换，**不会自动进容器** |
| 2 | `tc-seata` 崩溃，报 `No qualifying bean of type 'ServletWebServerFactory'` | 挂载的 `application.yml` **整个替换**了镜像默认配置，漏了 `spring.main.web-application-type: none` | 以镜像默认值为基底重写配置。**报错完全指不向配置文件**，我先误判成 JDK 问题换了镜像 |
| 3 | 查库中文显示 `????` | `docker exec ... mysql` 默认 `character_set_results=latin1` | 加 `--default-character-set=utf8mb4`。**数据本身是好的**，HEX 验证为标准 UTF-8 |
| 4 | Nacos 管理 API 返回 403 | 未初始化管理员密码 | `POST http://127.0.0.1:8848/nacos/v3/auth/user/admin`。**注意是 8848 不是控制台的 8849** |

**两处与计划的出入**：

- **Seata 2.5.0 没有 Web 控制台**。镜像 EXPOSE 了 7091，但 `ServerApplication` 里没有任何 Web 服务，7091 是空的（Docker 转发层会接受 TCP 连接，所以 `nc` 能连上、HTTP 却无响应，很容易误判）。已从 compose 移除该端口映射，规格 §6.5 的「在控制台观测回滚」也改为「查 undo_log + 应用日志」。
- **Nacos 初始化接口在 8848**，计划原本写的是 8849。

**中间件验证结果**：

```
MySQL 8.4.11        ✅  库 5 个；表数 3/3/2/3/1；种子 2/4/2/8/384
Redis               ✅  PONG
Nacos server  :8848 ✅  管理 API 可用（初始化密码后）
Nacos console :8849 ✅  HTTP 200（确认控制台在容器内 8080）
Seata         :8091 ✅  已注册到 Nacos，healthyInstanceCount=1
Sentinel      :8858 ✅  HTTP 200
Zipkin        :9411 ✅  HTTP 302（重定向到 UI，正常）
Kafka         :9092 ✅  无 topic（尚未创建，符合预期）
undo_log            ✅  恰好分布在 user / seat / order 三个库，movie / payment 没有
```
## 本计划的完成标志

- [x] `docker compose ps` 显示 7 个核心中间件全部 Up，`tc-mysql` 为 `(healthy)` —— 2026-10-16 实测通过
- [x] Nacos 控制台 `http://127.0.0.1:8849/` 能打开 —— HTTP 200
- [x] 5 个 schema 建好，`users=2 / movies=4 / cinemas=2 / schedules=8 / seats=384` —— 全部对得上
- [x] 中文种子数据在 mysql 客户端里显示正常 —— 需带 `--default-character-set=utf8mb4`，HEX 验证为标准 UTF-8
- [x] `docker exec tc-mysql mysql -uticket -pticket123` 能连上并查询 —— 查到 384
- [x] `mvn clean install` 全绿 —— BUILD SUCCESS
- [x] `result/`、`exception/` 两组单测通过，共 8 个 —— 8/8
- [x] `mvn -pl ticket-common dependency:tree` 确认 Web 栈为 optional —— 三个依赖均标 `(optional)`

**关于 Redisson 的那半句已完成，但换了个方式验证**：`ticket-common` 不依赖 Redisson（它是 seat/order 服务才用的），所以在该模块上跑 `dependency:tree` 看不到它。改用独立临时工程实测，结论是 `redisson-spring-data-35:3.52.0`、无 Lettuce/Jedis、Netty `4.1.135.Final` 与 Boot 3.5.16 管理版本一致。结果已记入规格 §15。
