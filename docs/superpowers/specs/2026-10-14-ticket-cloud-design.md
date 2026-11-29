# ticket_cloud 设计规格

> 一个用于学习生产级微服务实践的在线选座购票系统。
> 日期：2026-10-14

## 1. 背景与目标

### 目标

用一个**业务完整但不臃肿**的在线选座购票系统，把一套主流微服务技术栈跑通，并且让每个组件都出现在它**真正该出现的位置**，而不是各搭一个 demo。

学完这个项目应该能回答的问题：

- 一个请求从 Gateway 进来，怎么跨 6 个服务、跨 Kafka 传递同一个 traceId？
- 下单时三个库要同时改，其中一个失败了怎么办？undo_log 里到底记了什么？
- Sentinel 的热点参数限流和普通 QPS 限流分别解决什么问题？规则怎么持久化？
- 服务间调用超时了，是重试、是熔断、还是降级？分别怎么配？
- 日志在 Kibana 里怎么按 traceId 还原一次请求的全貌？它和 Zipkin 的瀑布图怎么互相印证？

### 非目标

本项目**不**追求：

- 完整的电商/票务业务功能（不做选座可视化、不做退改签、不做优惠券、不做会员等级）
- 前端界面（用 curl 脚本和压测脚本验证）
- 高可用部署（不搭 k8s、不做多机房、不做分库分表）
- 性能调优（不调 JVM 参数、不做连接池精调）

### 本机环境约束（影响选型的事实）

| 约束 | 事实 | 影响 |
|---|---|---|
| JDK | 只有 17.0.12 | 全套版本必须兼容 JDK 17 |
| Maven | 3.9.9，仓库在 `C:\java\maven\apache-maven-3.9.9\repository` | 不是默认 `~/.m2` |
| 控制台 | GBK（代码页 936） | 应用日志中文在 Git Bash 里显示为乱码，是读取方问题，**不要改 `logging.charset`** |
| MySQL | 本机 5.7.30 占用 3306 | Docker MySQL 必须用 3307 |
| 虚拟化 | 无 Docker、无 WSL；有 VMware | 需装 Docker Desktop + WSL2 |
| 网络 | `raw.githubusercontent.com` 间歇不可达 | 拉 Docker 镜像需配加速器 |
| Netty DNS | 自带 DNS 解析器会撞上 VMware 死地址（`192.168.168.2`），冷解析 20.9 秒 | **Gateway 是 WebFlux，必然带 `netty-resolver-dns`，是头号受害者** |
| 硬件 | 32GB 内存 / 453GB 可用 / 12 逻辑核 | 够跑全套 |

## 2. 技术栈与版本

| 组件 | 版本 | 备注 |
|---|---|---|
| JDK | 17.0.12 | |
| Spring Boot | 3.5.x | 3.x 最后一条线 |
| Spring Cloud | 2025.0.x | 须与 SCA 父 POM 对齐 |
| Spring Cloud Alibaba | 2025.0.0.0 | 官方基线 `maven.compiler.target=17` |
| Nacos 客户端 | 3.0.3 | 由 SCA 管理 |
| Sentinel 核心 | 1.8.9 | 由 SCA 管理 |
| Seata | 2.5.0 | 由 SCA 管理 |
| 链路追踪 | `micrometer-tracing-bridge-brave` 1.5.x + `zipkin-reporter-brave` | Sleuth 的官方继任者 |
| Nacos Server | 3.0.3 | Docker |
| Sentinel Dashboard | 1.8.9 | Docker |
| Seata Server | 2.5.0 | Docker |
| MySQL | 8.4 | Docker，映射 3307 |
| Redis | 7.4 | Docker |
| Redisson | **3.52.0** | 唯一 Redis 客户端。**不能用 4.x**——见下方说明 |
| Kafka | 4.x | Docker，KRaft 模式（无 ZooKeeper）。业务事件总线 + 日志管道 |
| RocketMQ | 5.3.2（Server）/ 5.2.2（gRPC client） | Docker。**只用于订单超时关单的定时消息** |
| Elasticsearch / Logstash / Kibana / Filebeat | 8.x | Docker |
| Prometheus / Grafana / AlertManager | 3.x / 11.x / 0.28 | Docker |

**数据访问层**：MyBatis-Plus。选它的理由是与已有的 `mini_mall` 保持一致，你可以复用已经建立的心智模型（`BaseMapper`、条件构造器、分页插件），把注意力留给中间件而不是 ORM。座位与账户的并发控制用 MyBatis-Plus 的 `@Version` 乐观锁（对应各表的 `version` 字段）。

**其余基础依赖**：`jjwt` 0.12.x（JWT）、`spring-security-crypto`（仅取 BCrypt，不引入完整 Spring Security）、`logstash-logback-encoder`（JSON 日志）、`spring-kafka`、`rocketmq-client-java`（5.x gRPC，shaded）、`redisson-spring-boot-starter`、`spring-boot-starter-validation`。

**Redis 客户端只保留一套**：项目用 `redisson-spring-boot-starter`，它自动注册 `RedissonConnectionFactory`，让 `RedisTemplate` / `@Cacheable` 这类 Spring Data Redis 的 API 底层也走 Redisson 的连接池——**一套连接、两套 API**。

注意它同时会**传递引入** `spring-boot-starter-data-redis`（连带 Lettuce 客户端），所以"一套连接"不是自动成立的：实现时要用 `mvn dependency:tree` 确认，并排除掉 Lettuce，否则会有两条连接池同时连着 Redis，调试时很难看清一条命令从哪条通道出去。

**关于 Sleuth**：`spring-cloud-starter-sleuth` 最后一版是 3.1.11（Spring Cloud 2021.0.x 线），官方在 Spring Cloud 2022 起移除。现役方案是 Micrometer Tracing + Brave，同样是 Brave 内核、同样上报 Zipkin，注解仍是 `@NewSpan`、注入仍是 `Tracer`。本项目采用后者。

**关于 Redisson 的版本红线**：`redisson-spring-boot-starter` 的版本**必须与其内部的 `redisson-spring-data-XX` 模块对位 Spring Boot 版本**，否则 `RedisConnectionFactory` 自动装配会失败：

| starter 版本 | 携带模块 | 对位 Boot |
|---|---|---|
| **3.52.0** | `redisson-spring-data-35` | **Boot 3.5** ✅ 本项目用这个 |
| 4.0.0 / 4.5.0 | `redisson-spring-data-40` | Boot 4.0 |
| 4.8.0（当前 release） | `redisson-spring-data-41` | Boot 4.1 |

**不能只看「最新版」就升**——那会直接把项目升到 Boot 4 线。3.52.0 是 3.x 线最后一版，也是唯一对位 Boot 3.5 的版本。

**小版本在实现时从 Maven Central 逐个核实后写入 POM**，不凭记忆填坐标。

## 3. 服务拆分

7 个微服务 + 1 个公共模块。

| 模块 | 端口 | 职责 | 数据库 |
|---|---|---|---|
| `ticket-gateway` | 8080 | 统一入口、路由、JWT 鉴权、Sentinel 网关限流 | 无 |
| `ticket-user-service` | 8081 | 注册登录、用户资料、**账户余额与冻结余额** | `ticket_user` |
| `ticket-movie-service` | 8082 | 影片、影院、场次查询（只读） | `ticket_movie` |
| `ticket-seat-service` | 8083 / 8084 | 座位图查询、锁座/解锁 | `ticket_seat` |
| `ticket-order-service` | 8085 | 下单编排、订单查询、超时关单 | `ticket_order` |
| `ticket-payment-service` | 8086 | 模拟支付、支付流水、支付回调 | `ticket_payment` |
| `ticket-notification-service` | 8087 | Kafka 消费：出票通知；接收 AlertManager 告警 | 无（可留 Redis 存通知记录） |
| `ticket-common` | — | 统一响应、全局异常、traceId 透传、Feign 拦截器、日志 JSON 配置 | — |

**边界铁律**：每个服务独占自己的库，服务间只通过 **Feign（同步）** 或 **Kafka（异步）** 通信，**任何服务不得跨库查表**。这是 Seata 能成立的前提——如果 order-service 可以直接更新 seat 表，就没有分布式事务可言了。

RocketMQ **不承担服务间通信**，只承担 order-service 自己的定时关单触发（见 5.3）。不要用它替换或复制 Kafka 的业务事件。

`ticket-seat-service` 特意设计为可起两个实例（8083、8084），用于给 LoadBalancer 提供真实的负载均衡对象。

## 4. 领域模型与数据库

### 4.1 ticket_user

```sql
CREATE TABLE `user` (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  username VARCHAR(64) NOT NULL UNIQUE,
  password VARCHAR(100) NOT NULL,        -- BCrypt
  nickname VARCHAR(64),
  phone VARCHAR(20),
  status TINYINT DEFAULT 1,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE account (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL UNIQUE,
  balance DECIMAL(12,2) NOT NULL DEFAULT 0,        -- 可用余额
  frozen_balance DECIMAL(12,2) NOT NULL DEFAULT 0, -- 冻结余额
  version INT NOT NULL DEFAULT 0,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);
```

**为什么有 `frozen_balance`**：下单时把钱从可用余额转到冻结余额（预授权），支付成功才真正扣掉，超时取消则解冻退回。这是真实票务/电商的做法，也是本项目 Seata 全局事务的第三个分支。

### 4.2 ticket_movie

```sql
CREATE TABLE movie (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  title VARCHAR(128) NOT NULL,
  director VARCHAR(64),
  actors VARCHAR(255),
  duration_min INT,
  rating DECIMAL(3,1),
  release_date DATE,
  status TINYINT DEFAULT 1
);

CREATE TABLE cinema (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  name VARCHAR(128) NOT NULL,
  city VARCHAR(32),
  address VARCHAR(255)
);

CREATE TABLE schedule (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  movie_id BIGINT NOT NULL,
  cinema_id BIGINT NOT NULL,
  hall_name VARCHAR(64),
  start_time DATETIME NOT NULL,
  end_time DATETIME NOT NULL,
  price DECIMAL(10,2) NOT NULL,
  status TINYINT DEFAULT 1,
  INDEX idx_movie (movie_id)
);
```

movie-service 是**纯只读**服务，因此**不参与 Seata 全局事务，也没有 undo_log 表**。

### 4.3 ticket_seat

```sql
CREATE TABLE seat (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  schedule_id BIGINT NOT NULL,
  row_no INT NOT NULL,
  col_no INT NOT NULL,
  seat_type TINYINT DEFAULT 0,
  status TINYINT NOT NULL DEFAULT 0,     -- 0可售 1已锁 2已售
  order_no VARCHAR(32),
  lock_expire_at DATETIME,
  version INT NOT NULL DEFAULT 0,
  UNIQUE KEY uk_schedule_seat (schedule_id, row_no, col_no),
  INDEX idx_order_no (order_no)
);
```

座位状态同时存在于两处：**Redis**（热点读 + 原子占位）与 **MySQL**（权威数据）。

Redis 侧的 Redisson 结构：

| Key | Redisson 类型 | 用途 |
|---|---|---|
| `seat:map:{scheduleId}` | `RMap<Integer, String>` | 座位图缓存，`0/1/2` → 状态，避免每次都查库 |
| `seat:occupy:{scheduleId}:{row}-{col}` | `RBucket<String>` | 座位占位，value = orderNo，**带 TTL** |

**占位用 `RBucket.trySet(orderNo, 15, TimeUnit.MINUTES)`** —— 它对应 Redis 的 `SET key value NX PX ttl`，本身就是一个原子操作，**不需要加锁**。抢不到的请求直接得到"座位已被占"，天然无锁、无阻塞、无死锁。TTL 到期自动释放未完成下单的座位，**不需要额外写清理逻辑**——这正是"选座"这个场景最适合的解法。

数据库的 `lock_expire_at` 字段仍然保留，它是占位的**审计记录**（事后能查出座位被谁锁了多久），但**不是**超时释放的驱动机制。驱动机制是 Redis 的 TTL。

### 4.4 ticket_order

```sql
CREATE TABLE `order` (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no VARCHAR(32) NOT NULL UNIQUE,
  user_id BIGINT NOT NULL,
  schedule_id BIGINT NOT NULL,
  seat_ids VARCHAR(255) NOT NULL,        -- JSON 数组
  total_amount DECIMAL(10,2) NOT NULL,
  status VARCHAR(24) NOT NULL,           -- PENDING_PAYMENT/PAID/COMPLETED/CANCELLED/REFUNDED
  expire_at DATETIME NOT NULL,
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  paid_at DATETIME,
  INDEX idx_user (user_id),
  INDEX idx_status_expire (status, expire_at)
);

CREATE TABLE order_item (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no VARCHAR(32) NOT NULL,
  seat_id BIGINT NOT NULL,
  price DECIMAL(10,2) NOT NULL,
  INDEX idx_order_no (order_no)
);
```

订单状态机：

```
PENDING_PAYMENT ──支付成功（同事务出票）──> COMPLETED
       │
       └──超时/主动取消──> CANCELLED   （释放座位）
                                     │
               已取消订单收到支付事件 ──全额退款──> REFUNDED
```

`PAID` 为历史兼容状态：旧数据仍可读取，新流程不再写入。状态推进与票据写入在同一个本地事务内完成（见 5.2）。

### 4.5 ticket_payment

```sql
CREATE TABLE payment (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  payment_no VARCHAR(32) NOT NULL UNIQUE,
  order_no VARCHAR(32) NOT NULL,
  user_id BIGINT NOT NULL,
  amount DECIMAL(10,2) NOT NULL,
  channel VARCHAR(24),                   -- ALIPAY / WECHAT / MOCK
  status VARCHAR(16) NOT NULL,           -- INIT / SUCCESS / FAILED
  paid_at DATETIME,
  INDEX idx_order_no (order_no)
);
```

**payment-service 不参与 Seata 全局事务**，它没有 `undo_log`。理由：支付在真实系统里是外部渠道回调驱动的异步环节，不在下单的同步事务里。这一点如果做错了（把支付塞进全局事务），是个典型的反模式。

### 4.6 undo_log

`ticket_user`、`ticket_seat`、`ticket_order` 三个库各有一张 Seata AT 模式的 `undo_log` 表（表结构取自 Seata 2.5.0 官方 DDL）。`ticket_movie` 和 `ticket_payment` 没有。

### 4.7 种子数据

- 2 个用户：`alice` / `bob`，密码 `123456`，各预存 1000 元
- 4 部影片、2 家影院、8 个场次
- 每个场次 6 排 × 8 座 = 48 个座位（可售）

## 5. 核心业务流程

### 5.1 下单主链路（同步，Seata AT）

```
客户端
  │  POST /api/order  {scheduleId, seatIds[]}   Authorization: Bearer <jwt>
  ▼
Gateway (8080)
  ├─ JWT 全局过滤器 → 解析 userId，写入请求头 X-User-Id
  └─ Sentinel 网关限流
  ▼
order-service (8085)
  ├─ Redisson RLock 按 userId 加锁（防止同一用户并发重复下单）
  │
  @GlobalTransactional
  │
  ├─ ① 本地事务：写 ticket_order 的 order + order_item（PENDING_PAYMENT，expire_at = now+15min）
  │       【Seata 分支 1】
  │
  ├─ ② Feign → seat-service：锁座
  │       RBucket.trySet(orderNo, TTL=15min) 原子占位（无锁）
  │       → ticket_seat.seat 落位（status=1, order_no, lock_expire_at）
  │       【Seata 分支 2】
  │
  └─ ③ 若 ② 失败 → 抛异常 → Seata TC 通知全部分支回滚
         各分支用 undo_log 反向补偿 → order、seat 两个库恢复到事务前状态
  ▼
提交成功 → RocketMQ 定时消息投递关单任务（deliveryTimestamp = order.expireAt）
         → Kafka 发 ticket.order.created
```

> **历史说明（已移除）**：早期版本在下单全局事务里还有第三个分支——`Feign → user-service`
> 冻结余额（`balance -= amount, frozen_balance += amount`）。资金改由微信支付实时收取后，
> 若同时冻结余额会造成同一笔订单被扣两次，因此**该分支已从现行流程中删除**。
> Seata 全局事务现在只覆盖 order 写单和 seat 锁座两个分支；账户余额仅保留为钱包能力，
> 不参与下单（与 5.2、5.3 一致）。

### 5.2 支付与出票（异步，Kafka）

```
客户端 POST /api/payment  {orderNo}
  ▼
payment-service (8086)
  ├─ 生成 payment 流水（INIT）
  ├─ 模拟支付渠道（可配置成功率 / 延迟）
  └─ 成功 → payment 置 SUCCESS → Kafka 发 ticket.payment.succeeded
  ▼
  ├─ order-service 消费（group: order-service-payment-group）
  │     order: PENDING_PAYMENT → COMPLETED（同事务为每个座位写 ticket）
  │     发 ticket.tickets.issued（notification 消费后记录出票通知）
  │     订单已取消则整额退款（CANCELLED → REFUNDED），不产生票据
  │
  └─ notification-service 消费（group: notification-service-group）
        订阅 ticket.tickets.issued，模拟发送出票通知
        （日志 + 写入 Redis 通知记录，payload 带真实票号）
```

### 5.3 超时关单（RocketMQ 定时消息 + 扫表双保险）

1. **RocketMQ 5.x 定时消息**：下单成功后向 DELAY 类型 topic `ticket-order-timeout` 发送一条消息，`setDeliveryTimestamp(order.expireAt)`；到点由 order-service 的 `OrderTimeoutMessageListener` 消费，调用 `OrderService.cancel(orderNo, "TIMEOUT")`
2. **定时补偿扫描**：order-service 每 30 秒扫 `status=PENDING_PAYMENT AND expire_at < now()`，兜底处理 RocketMQ 不可用、消息丢失、消费失败等异常

关单动作不变：释放座位（Feign → seat-service）+ 订单置 CANCELLED。资金走微信支付，不经余额账本，没有冻结/解冻这一步。

**为什么不用 Kafka 延迟消息**：Kafka 没有原生延迟投递，只能自建多级延迟 topic 或引入时间轮组件。RocketMQ 5.x 原生支持任意时刻的定时消息（默认最大 24 小时），并且自带消费重试与死信队列，正好补上社区版 Redisson 延迟队列没有 ack/DLQ 的缺口。

**为什么不用 Redisson 延迟队列**：设计早期打算用 `RReliableQueue`，但它是 Redisson PRO 功能，社区版 3.52.0 直接抛 `UnsupportedOperationException`；退而求其次的 `RDelayedQueue + RBlockingQueue` 没有 ack、投递次数上限和死信，可靠性只能靠「成功才 poll」+ 扫表补。RocketMQ 接管精确触发后，Redisson 只保留锁与座位占位。

**两个 MQ 的职责边界**：Kafka = 业务事件总线（广播、多消费组、可回放）+ 日志管道；RocketMQ = order-service 内部的定时关单触发。两者不重叠，不要用 RocketMQ 重发业务事件。

**双保险不能省**：只做定时消息会因 RocketMQ 不可用或消息丢失而漏单；只做定时扫描则在订单量上来后精度差、扫表压力大。两者是互补而非冗余。

**投递是至少一次**：可能重复。`OrderService.cancel()` 用条件 UPDATE（只对 `PENDING_PAYMENT` 生效）保证幂等；重复消息返回 `false` 并按成功确认，不会二次释放座位。

### 5.4 三路可观测

```
链路  Gateway → 各服务 → Feign → Kafka 生产者 → Kafka 消费者    同一个 traceId 贯穿
日志  logback JSON 写文件 → Filebeat → Kafka(ticket.logs) → Logstash → ES → Kibana
指标  /actuator/prometheus ← Prometheus 抓取 → Grafana 面板 + AlertManager 告警 → webhook
```

## 6. 技术栈落点详述

### 6.1 Nacos（注册中心 + 配置中心）

**注册**：全部 7 个服务注册到 Nacos，`spring.cloud.nacos.discovery.server-addr=127.0.0.1:8848`。

**配置**：全部配置外置到 Nacos，本地 `application.yml` 只保留 `spring.application.name` 和 Nacos 地址。

| DataId | Group | 内容 |
|---|---|---|
| `ticket-common.yml` | `TICKET_GROUP` | 共享配置：日志、Actuator、Kafka、Redis 连接 |
| `ticket-gateway.yml` | `TICKET_GROUP` | 路由规则、Sentinel 网关配置 |
| `ticket-order-service.yml` | `TICKET_GROUP` | Seata、Feign 超时、订单超时时长 |
| （其余服务各一份） | | |

**命名空间**：`dev` 与 `prod` 两个 namespace，演示环境隔离。

**动态刷新**：`ticket.order.timeout-minutes` 改完不重启即生效，通过 `@RefreshScope` + `/actuator/refresh` 演示。

**Nacos 3.x 与 2.x 的几个关键差异**（会直接导致"照着 2.x 教程做但打不开控制台"）：

1. **控制台不再挂在 `8848/nacos`**，而是独立端口 8080（`nacos.console.port`）。容器内 8080 与我们的 Gateway 冲突，因此映射到宿主 **8849**。控制台地址是 `http://127.0.0.1:8849/`。
2. **控制台鉴权默认开启**（`nacos.core.auth.console.enabled=true`），但**客户端访问鉴权默认关闭**（`nacos.core.auth.enabled=false`）——所以服务注册与配置读取开箱即用，只有控制台需要登录。
3. **自 2.4.0 起不再内置默认管理员密码**。首次启动必须初始化：`POST http://127.0.0.1:8848/nacos/v3/auth/user/admin -d "password=nacos"`。

   **注意这个接口在 server 端口 8848 上，不在控制台的 8849 上**——在 8849 上会返回 `No static resource nacos/v3/auth/user/admin.`（已实测）。用 8848 初始化后，即可用 `POST /nacos/v3/auth/user/login` 换取 accessToken 调管理 API。
4. **API 路径切到 `/nacos/v3/...`**，配置文件里的 `server.port` 被重命名为 `nacos.server.main.port`——直接抄 2.x 的 `application.properties` 会静默失效。

**依赖引入方式**：Spring Boot 3 起不再用 `bootstrap.yml`，改用 `spring.config.import=nacos:ticket-gateway.yml` 的形式导入配置。项目里**不引 `spring-cloud-starter-bootstrap`**。

### 6.2 Gateway

- 路由：按服务名 `lb://ticket-order-service` 方式配置，而非写死 URL
- 断言：Path + Method
- **自定义全局过滤器** `JwtAuthFilter`：校验 JWT，把 `userId` 写入下游请求头 `X-User-Id`。下游服务信任该请求头，不再各自验 token——**这是网关模式的核心价值**
- 白名单：`/api/user/login`、`/api/user/register`、`/api/movie/**` 放行
- 跨域配置
- Sentinel 网关限流（见 6.4）

### 6.3 OpenFeign + LoadBalancer

**调用关系**：

| 调用方 | 被调用方 | 用途 |
|---|---|---|
| order | seat | 锁座 / 释放座位 |
| order | user | 冻结余额 / 扣减 / 解冻 |
| order | movie | 查场次与票价 |
| payment | order | 查订单详情 |

**配置要点**：

- 超时：连接 2s / 读取 5s（`feign.client.config.default.*`）
- 重试：**只对幂等的 GET 开启**，POST（锁座）绝不重试——重试锁座会造成重复占位
- Fallback：三个 Feign 客户端统一用 `@FeignClient(fallbackFactory = XxxClientFallbackFactory.class)`。工厂能拿到触发异常，区分超时 / 连接失败 / 下游 5xx / Sentinel 熔断，并记录日志和指标；锁座失败返回 `SERVICE_UNAVAILABLE(503)`，而不是抛 500
- **请求头透传**：`ticket-common` 提供 `FeignTraceInterceptor`，把 `X-User-Id` 和 traceId 传下去

**LoadBalancer**：

- 默认轮询策略。启动 seat-service 两个实例（8083、8084），观察请求交替落到两个端口
- 演示切换为 `RandomLoadBalancer`
- 演示一个**自定义策略** `WeightedRandomLoadBalancer`：读取 Nacos 实例元数据里的 `metadata.weight`，做加权随机。在 Nacos 控制台把 8084 实例的 weight 改成 10、8083 改成 1，观察流量倾斜，**改完实时生效无需重启**——这是灰度发布的基础设施

### 6.4 Sentinel

**四个层次**，每层解决不同问题：

**① Gateway 层**（接口级 QPS 限流）

| 资源 | 规则 | 场景 |
|---|---|---|
| `/api/order/**` | QPS 50，快速失败 | 保护下单入口 |
| `/api/movie/**` | QPS 200 | 查询接口 |
| 路由级 | QPS 300 | 全站总闸 |

**② movie-service 热点参数限流**（这是 Sentinel 最有特色的能力）

对 `GET /api/schedule/{scheduleId}` 按 `scheduleId` 做热点参数限流，单个 scheduleId QPS 20。场景：一部大片开票瞬间，所有请求打在同一个 `scheduleId` 上，普通 QPS 限流会连带限死其他场次，热点参数限流只限这一个。

**③ order-service 熔断降级**

对 Feign 调 seat-service 的资源配熔断规则：慢调用比例 > 50%（RT > 500ms）或异常比例 > 30% → 熔断 10 秒 → 走 fallback。

**④ 规则持久化到 Nacos**（生产必讲）

默认 Sentinel 规则存在 Dashboard 内存里，**重启就丢**。本项目配 `sentinel-datasource-nacos`，规则落 Nacos：

| DataId | 内容 |
|---|---|
| `sentinel-gateway-flow-rules` | 网关流控规则 |
| `sentinel-movie-hot-rules` | 热点参数规则 |
| `sentinel-order-degrade-rules` | 熔断规则 |

应用启动时从 Nacos 拉取，Dashboard 里改规则也推回 Nacos。

**⑤ 系统自适应保护**（进阶）：Gateway 上配 `load1` 系统规则。

### 6.5 Seata AT 模式

- **TC**：Seata Server 2.5.0，Docker 独立部署
- **TM/发起方**：order-service，`@GlobalTransactional` 标在 `OrderService.create()` 上
- **RM/分支方**：order（写订单）、seat（锁座）、user（冻结余额）
- **模式**：AT。各分支库有 `undo_log` 表，Seata 自动生成前后镜像，回滚时反向补偿
- **注册**：各服务以 `seata` 为事务分组名注册到 Nacos

**故障注入开关**（为了让回滚可复现）

在 `ticket-order-service` 加配置项：

```yaml
ticket:
  chaos:
    order-fail-after-seat-lock: false   # true → 锁座成功后、冻结余额前抛异常
    order-fail-after-balance-freeze: false  # true → 冻结余额成功后抛异常
```

打开任一开关，下单必定失败，观察：
1. 三个库的数据**全部回到下单前**（用 SQL 对比）
2. `undo_log` 表在事务结束后被清空
3. 应用日志里能看到 `Global transaction ... rollbacked` 字样

**注意：Seata 2.5.0 没有内置 Web 控制台。** 镜像虽然 EXPOSE 了 7091，但 `ServerApplication` 里没有任何 Web 服务，那个端口是空的（Seata 2.x 已把控制台拆成独立部署）。所以全局事务的观测只能靠 **SQL 查 `undo_log` + 应用日志**，不要按 1.x 的经验去找 7091 上的界面。

### 6.6 Kafka

**业务 topic**：

| Topic | 分区 | 生产者 | 消费者 | key |
|---|---|---|---|---|
| `ticket.order.created` | 3 | order | notification | order_no |
| `ticket.payment.succeeded` | 3 | payment | order, notification | order_no |
| `ticket.order.paid` | 3 | order | notification | order_no |
| `ticket.order.cancelled` | 3 | order | notification | order_no |

**超时关单不走 Kafka**，由 RocketMQ 定时消息负责（见 5.3）。Kafka 只做业务事件总线与日志管道。

**key 选 `order_no`** 的理由：同一订单的所有消息落到同一分区，**分区内有序**，避免"先收到支付成功、后收到订单创建"这类乱序。

**日志 topic**：`ticket.logs`（6 分区），由 Filebeat 写入，Logstash 消费。

**生产要点**（本项目都要实现）：

- **幂等消费**：notification 按 `order_no + 事件类型` 去重（Redisson `RBucket.trySet`），避免重复出票
- **手动 ack**：`ack-mode: manual_immediate`，业务处理成功才提交 offset
- **死信队列**：每个业务 topic 配对应的 `.DLT`（如 `ticket.order.created.DLT`），消费失败重试 3 次后转入，不无限阻塞分区
- **消费者组**：order 和 notification 用不同 group，同一事件各消费一次
- **消费者是普通阻塞监听器**，不是 reactive，与 Gateway 的 WebFlux 无关

### 6.7 Redisson

Redisson 在本项目承担三件事，每件都在它该在的位置。

> 订单超时关单的延迟触发已改由 RocketMQ 负责（见 5.3）。Redisson 不再承担延迟队列——
> 社区版的 `RDelayedQueue` 没有 ack/DLQ，`RReliableQueue` 又是 PRO 功能。

**① 分布式锁 `RLock` —— 防止同一用户并发重复下单**

下单入口按 `userId` 加锁：

```java
RLock lock = redissonClient.getLock("order:lock:user:" + userId);
boolean acquired = lock.tryLock(0, 10, TimeUnit.SECONDS);
if (!acquired) throw new BusinessException("操作太频繁，请稍后再试");
try {
    // 检查用户是否有未支付订单 → 没有则创建订单
} finally {
    if (lock.isHeldByCurrentThread()) lock.unlock();
}
```

**这是一个真正需要锁的场景**："检查用户是否有未支付订单" → "没有则创建"，是典型的 check-then-act，用原子操作解决不了。反过来，座位占位**不需要锁**（`RBucket.trySet` 本身就是原子的）。把这两者放在一起对照，是理解"什么时候该用分布式锁"的最好材料。

**三个必讲的知识点**：

1. **`tryLock` 的参数含义**：`tryLock(waitTime, leaseTime, unit)`。`waitTime=0` 表示不等待、抢不到立即返回，适合"抢不到就走"的场景；`waitTime>0` 会阻塞等待，要小心在 Web 线程上等太久。
2. **看门狗（Watchdog）机制**：不传 `leaseTime` 时，Redisson 启动看门狗，每 10 秒自动续期（`lockWatchdogTimeout` 默认 30s 的 1/3），直到业务结束或客户端下线。**传了 `leaseTime` 就不会续期**，到点强制释放——如果业务执行时间超过 `leaseTime`，锁会提前消失，其他线程趁虚而入。**这是分布式锁最经典的线上事故**，手册里会做一次故障注入把它演示出来。
3. **释放锁必须判 `isHeldByCurrentThread()`**，否则业务超时后锁已被别人持有，你的 `unlock()` 会去删别人的锁（Redisson 会抛 `IllegalMonitorStateException`，但显式判断更清晰）。

**② 座位原子占位 `RBucket.trySet`** —— 见 4.3，无锁方案 + TTL 自动释放。

**③ 读写锁 `RReadWriteLock`（进阶演示）** —— 座位图是典型的读多写少。手册里演示读锁并发读座位图、写锁串行化锁座操作，并与 `RLock` 的效果对比。

**明确不启用的能力**：Redisson 自带 `RRateLimiter`（限流器），**本项目不配置它**。限流统一交给 Sentinel——Sentinel 是服务治理维度（集群限流、热点参数、熔断降级、规则动态推送），Redisson 的限流器是 Redis 单 key 计数维度。两者职责不同，同时启用只会让人搞不清"到底该在哪限流"。手册里会对比讲清这个差异，但不落规则。

### 6.8 链路追踪（Micrometer Tracing + Brave → Zipkin）

- 依赖：`micrometer-tracing-bridge-brave`、`zipkin-reporter-brave`、`spring-boot-starter-actuator`
- 上报：`management.zipkin.tracing.endpoint=http://127.0.0.1:9411/api/v2/spans`
- 采样率：dev 环境 `management.tracing.sampling.probability=1.0`（全采），并在演练手册里演示改成 0.1 的效果
- **注解式埋点**：`@NewSpan` 在 `OrderService.create` 上自定义 span
- **Kafka 断链是重点**：Spring Kafka 的 `KafkaTemplate` 与 `@KafkaListener` 已由 Micrometer 自动埋点（消息头传递 traceparent）。**必须验证**消费者端生成的 span 与生产者端是同一个 traceId，这是最容易断的一环
- **MDC**：Micrometer Tracing 自动把 `traceId` / `spanId` 写入 MDC，供 logback 使用

### 6.9 日志与 ELK

**应用侧**：

- `logback-spring.xml` + `logstash-logback-encoder` 输出 **JSON** 到 `logs/<service-name>.json`
- JSON 字段：`@timestamp`、`service`、`level`、`logger_name`、`message`、`traceId`、`spanId`、`thread_name`、`stack_trace`
- 控制台同时保留**人类可读**格式（开发时看）

**采集链路**：

```
logs/*.json → Filebeat → Kafka(ticket.logs) → Logstash → Elasticsearch → Kibana
```

走 Kafka 而不是 Filebeat 直发 Logstash，是为了让 Kafka 也承担真实职责（日志缓冲、削峰、多消费者复用），同时演示 Kafka 作为管道中间件的用法。

**Logstash 配置**：`input { kafka { topics => ["ticket.logs"] } }` → `filter { json { source => "message" } }` → `output { elasticsearch { index => "ticket-logs-%{+YYYY.MM.dd}" } }`

**Kibana**：index pattern `ticket-logs-*`，保存一个"按 traceId 查一次下单的全链路日志"的检索。

**对照实验**（本项目最有价值的一个练习）：拿同一个 traceId，在 Zipkin 看服务调用瀑布图，在 Kibana 看 7 个服务的日志按时间排序——两者应该完全吻合。不一致就说明埋点或采集有问题。

### 6.10 Prometheus + Grafana

**指标暴露**：每个服务 `spring-boot-starter-actuator` + `micrometer-registry-prometheus`，暴露 `/actuator/prometheus`。自定义业务指标用 `MeterRegistry` 埋点（下单数、锁座失败数、支付成功率）。

**Prometheus 抓取目标**：

| Job | 目标 |
|---|---|
| `ticket-services` | 7 个服务的 `/actuator/prometheus` |
| `kafka` | kafka-exporter :9308 |
| `mysql` | mysqld-exporter :9104 |
| `redis` | redis-exporter :9121 |

**Grafana**：

- 导入现成面板：JVM (Micrometer) 4701、Spring Boot 2.1 System Monitor 11378
- 自建"购票业务大盘"：QPS、P99、错误率、下单成功率、锁座失败率、Kafka lag

### 6.11 AlertManager

**告警规则**：

| 规则 | 表达式 | 持续 |
|---|---|---|
| `ServiceDown` | `up == 0` | 1m |
| `HighErrorRate` | 5xx 比例 > 5% | 2m |
| `SlowResponse` | P99 > 1000ms | 3m |
| `KafkaConsumerLag` | lag > 1000 | 5m |
| `GlobalTransactionFailure` | Seata 全局事务失败 > 0 | 1m |

**告警出口**：全部 route 到 webhook `http://127.0.0.1:8087/api/alert/webhook`，由 notification-service 接收并打印日志。

**为什么不用邮件**：配 SMTP 是纯粹的噪音，会掩盖"告警链路是否真的通"这个学习点。webhook 打到自己的服务上，能立刻在日志里看到告警原文，并且这个动作本身也会被 ELK 采集到——**一次演练同时验证了告警和日志两条链路**。

## 7. 端口规划

### 微服务（IDE 本地运行）

| 服务 | 端口 |
|---|---|
| gateway | 8080 |
| user-service | 8081 |
| movie-service | 8082 |
| seat-service（实例 1 / 2） | 8083 / 8084 |
| order-service | 8085 |
| payment-service | 8086 |
| notification-service | 8087 |

### 中间件（Docker 运行）

| 组件 | 端口 |
|---|---|
| Nacos | 8848（server 主端口 + OpenAPI）、9848、9849（gRPC）、**8849 → 容器 8080（控制台）** |
| Sentinel Dashboard | 8858 |
| Seata Server | 8091（事务端口）。**7091 无控制台**——Seata 2.x 已把控制台从 server 中拆出 |
| Zipkin | 9411 |
| MySQL | **3307**（3306 被本机 MySQL 5.7 占用） |
| Redis | 6379 |
| Kafka | 9092 |
| RocketMQ NameServer | 9876 |
| RocketMQ Proxy | **18081 → 容器 8081**（宿主 8081 被 user-service 占用） |
| Elasticsearch | 9200 |
| Kibana | 5601 |
| Logstash | 5044（beats）、9600（api） |
| Prometheus | 9090 |
| Grafana | 3000 |
| AlertManager | 9093 |
| kafka-exporter | 9308 |
| mysqld-exporter | 9104 |
| redis-exporter | 9121 |

## 8. 目录结构

```
ticket_cloud/
├── pom.xml                            # 聚合父 POM，dependencyManagement 锁版本
├── README.md
├── CLAUDE.md                          # 给 AI 的项目指引（沿用你已有项目的习惯）
├── docker/
│   ├── docker-compose.yml
│   ├── .env
│   ├── init-sql/
│   │   ├── 01-init-databases.sql      # 建 5 个 schema + 用户
│   │   ├── 02-ticket-user.sql         # 含 undo_log
│   │   ├── 03-ticket-movie.sql
│   │   ├── 04-ticket-seat.sql         # 含 undo_log
│   │   ├── 05-ticket-order.sql        # 含 undo_log
│   │   ├── 06-ticket-payment.sql
│   │   └── 07-seed-data.sql
│   ├── nacos/
│   ├── sentinel/
│   ├── seata/
│   ├── rocketmq/
│   │   └── broker.conf                # broker + proxy 同容器（--enable-proxy）
│   ├── prometheus/
│   │   ├── prometheus.yml
│   │   └── alert-rules.yml
│   ├── alertmanager/
│   ├── grafana/
│   │   └── provisioning/              # datasource + dashboard 自动导入
│   ├── logstash/
│   └── filebeat/
├── ticket-common/
│   └── src/main/java/com/ticketcloud/common/
│       ├── result/                    # Result<T>、ResultCode
│       ├── exception/                 # BusinessException、GlobalExceptionHandler
│       ├── config/                    # FeignTraceInterceptor、JacksonConfig
│       └── logging/                   # logback-spring.xml、traceId 字段
├── ticket-gateway/
├── ticket-user-service/
├── ticket-movie-service/
├── ticket-seat-service/
├── ticket-order-service/
├── ticket-payment-service/
├── ticket-notification-service/
├── scripts/
│   ├── smoke.sh                       # curl 冒烟：登录 → 查场次 → 下单 → 支付
│   ├── load-test.sh                   # 压测：打满 Sentinel 限流
│   ├── chaos-seata-rollback.sh        # 故障注入：触发 Seata 跨库回滚
│   ├── chaos-lock-expire.sh           # 故障注入：演示 leaseTime 到期锁提前释放
│   ├── chaos-concurrent-order.sh      # 并发下单：验证 RLock 挡住重复下单
│   └── check-*.sh                     # 验证：对比回滚前后的库数据、Redis 占位
└── docs/
    ├── 00-architecture.md
    ├── 01-environment.md
    ├── 02-nacos.md
    ├── 03-gateway.md
    ├── 04-feign-loadbalancer.md
    ├── 05-sentinel.md
    ├── 06-redisson.md
    ├── 07-seata.md
    ├── 08-kafka.md
    ├── 09-tracing.md
    ├── 10-elk.md
    ├── 11-prometheus-grafana.md
    ├── 12-alertmanager.md
    ├── 13-integration.md
    ├── 14-troubleshooting.md
    └── superpowers/specs/
        └── 2026-10-14-ticket-cloud-design.md   # 本文件
```

## 9. 运行方式

**微服务在 IDE 里跑，中间件在 Docker 里跑。**

- 中间件：`cd docker && docker compose up -d`
- 微服务：IDE 里启动 7 个 Application 类（seat-service 起两个实例，第二个加 `-Dserver.port=8084`）

不把微服务放进 Docker 的理由：改了代码能立刻重启调试，`docker compose build` 每次几分钟对学习毫无增益。等 13 章"综合演练"时再演示一次容器化部署的写法作为补充。

## 10. 测试策略

**单元测试**（JUnit 5 + Mockito，**不连库、不连网、不起 Spring 容器**）：

| 测试类 | 守住什么 |
|---|---|
| `OrderServiceTest` | 订单状态机合法/非法流转、总价计算、重复下单拦截 |
| `SeatLockServiceTest` | 锁座幂等（同一订单重复锁同一座位不出错）、已售座位拒绝、锁过期释放 |
| `AccountServiceTest` | 余额不足拒绝、冻结/实扣/解冻的金额守恒 |
| `PaymentServiceTest` | 重复支付回调幂等 |
| `OrderLockTest` | `userId` 锁竞争时第二个请求被拒、业务异常时锁能释放 |
| `ChaosSwitchTest` | 故障注入开关打开时确实抛异常 |

涉及 Redisson 的单测用 `Mockito` mock 掉 `RedissonClient` 与 `RLock`，**不连真 Redis**——这样测试才能在没起中间件的情况下跑绿。

**接口层**：`scripts/smoke.sh` 用 curl 跑通完整链路（登录 → 查场次 → 下单 → 支付 → 查订单）。

**中间件集成**：靠演练手册的分步骤验证 + `scripts/chaos-*.sh` 故障注入 + SQL 对比。不写 Testcontainers——它会显著增加构建复杂度，而对"理解中间件怎么工作"帮助有限。

**Git Bash 发中文是 GBK 的坑**（你已记录过一次）：curl 里的中文用 `printf` 写 UTF-8 文件再 `--data-binary @file`。

## 11. 演练手册章节

每章统一结构：**目标 → 前置条件 → 操作步骤（含命令）→ 预期现象 → 原理说明 → 故障注入练习 → 排查清单**

| 章 | 主题 | 核心练习 |
|---|---|---|
| 01 | 环境准备 | WSL2 + Docker Desktop + 镜像加速 + Netty DNS 规避 |
| 02 | Nacos | 注册发现、配置中心、动态刷新、命名空间隔离 |
| 03 | Gateway | 路由、JWT 全局过滤器、跨域、下游信任 X-User-Id |
| 04 | Feign + LoadBalancer | 声明式调用、超时重试的边界、起两个 seat 实例看负载均衡 |
| 05 | Sentinel | 网关限流 → 热点参数限流 → 熔断降级 → 规则持久化 Nacos |
| 06 | Redisson | RLock 防重复下单、`trySet` 原子占位、看门狗与 leaseTime 陷阱、读写锁 |
| 07 | Seata | AT 跨三库事务、故意触发回滚、读 undo_log |
| 08 | Kafka + RocketMQ | 事件流、幂等消费、手动 ack、死信队列；RocketMQ 定时消息与消费重试 |
| 09 | 链路追踪 | traceId 贯穿、Kafka 消费端续链、采样率影响 |
| 10 | ELK | JSON 日志、Filebeat→Kafka→Logstash→ES、Kibana 按 traceId 检索 |
| 11 | Prometheus + Grafana | 指标暴露、抓取配置、业务大盘 |
| 12 | AlertManager | 告警规则、路由、webhook 到 notification-service |
| 13 | 综合演练 | 压测 + 全链路观测：一个请求在 Zipkin / Kibana / Grafana 三处的完整视图 |
| 14 | 故障排查 | 本项目实际踩过的坑，按现象 → 原因 → 对策组织 |

## 12. 实施顺序

| 阶段 | 内容 | 完成标志 |
|---|---|---|
| 1 | 环境准备：WSL2 + Docker Desktop + 镜像加速器 | `docker run hello-world` 成功 |
| 2 | `docker-compose.yml` + 初始化 SQL | 19 个中间件全绿，各控制台能打开 |
| 3 | 父 POM + `ticket-common` | `mvn -q compile` 通过 |
| 4 | user / movie / seat 三个服务 + 单测 | 冒烟脚本前半段通过 |
| 5 | order / payment / notification 三个服务 + 单测 | `scripts/smoke.sh` 全链跑通 |
| 6 | gateway | 所有请求从 8080 进 |
| 7 | 接入 Redisson → Sentinel → Seata → Tracing → JSON 日志 | 每接入一个，演练手册对应章节可复现 |
| 8 | ELK + Prometheus + Grafana + AlertManager | 三路可观测全部就位 |
| 9 | 演练手册 14 章 + 全部脚本 | 从零重装能按手册跑通 |

## 13. 风险与对策

| # | 风险 | 对策 |
|---|---|---|
| 1 | Docker Hub 拉镜像国内不稳，ES 镜像约 1GB | 配镜像加速器；必要时分批 `docker pull`；记录在 01 章 |
| 2 | **Netty DNS 撞 VMware 死地址**（本机实测冷解析 20.9s）——Gateway 是 WebFlux，必带 `netty-resolver-dns` | 所有中间件地址一律写 `127.0.0.1` 而非主机名，避免触发 DNS 查询；兜底方案是钉 hosts（Netty 会读 hosts，实测 142ms） |
| 3 | WSL2 与 VMware 共存冲突 | 需启用 Windows 虚拟化平台；VMware Workstation 16+ 已支持共存，更早版本会冲突 |
| 4 | 3306 被本机 MySQL 5.7 占用 | Docker MySQL 映射 3307（已确认 3306 被 PID 4660 占用） |
| 5 | 内存：ELK + Kafka + 7 个 Spring Boot ≈ 10–12GB | 32GB 够用；ES 堆限制 1GB；不用的中间件及时 `docker compose stop` |
| 6 | Seata 2.5.0 与 Boot 3.5 的实际适配 | SCA 官方声明支持，但真实踩坑不奇怪；所有坑记入 13 章 |
| 7 | Git Bash 发中文是 GBK，curl 会 500 | 用 `printf` 写 UTF-8 文件 + `--data-binary @file` |
| 8 | Maven 中央仓库坐标与实际版本不符 | 实现时逐个用 HTTP 查 Maven Central 元数据核实，不凭记忆写版本号 |
| 9 | **Redisson 自带 Netty**，其声明的 Netty 版本可能与 Spring Boot BOM 管理的版本冲突，且与 Gateway 的 reactor-netty 共用同一套 `netty-*` 包 | 由父 POM 的 `dependencyManagement` 统一锁定 Netty 版本；若出现 `NoSuchMethodError`/`LinkageError`，用 `mvn dependency:tree` 定位冲突来源并排除。**Redisson 的 Redis 地址一律写 `127.0.0.1`**，避免触发它自带的 DNS 解析器（与风险 2 同源） |
| 10 | **Redisson 看门狗与 `leaseTime` 的陷阱**——传了 `leaseTime` 就不会续期，业务超过该时长会把锁弄丢 | 这不是"风险"而是**必修内容**：手册 06 章专门做故障注入演示它 |
| 11 | RocketMQ 定时消息要求 topic 是 `message.type=DELAY`，且 topic 名不能带点 | `start-infra.sh` 用 `mqadmin updateTopic -a +message.type=DELAY` 显式建 topic；`autoCreateTopicEnable=false`，配错时发送直接失败而不是静默降级 |
| 12 | **RocketMQ 客户端是 Netty/gRPC 栈**，与风险 2 同源 | 客户端 endpoints 写 `127.0.0.1:18081`；Proxy 与 broker 同容器，`brokerIP1=127.0.0.1` |
| 13 | RocketMQ 定时消息是绝对时间戳，应用与 broker 时钟偏差会变成提前/延后关单 | 消费端对「提前超过 2 秒」的消息让位给扫表；本地 Docker Desktop 时钟通常同步 |
| 14 | RocketMQ 官方镜像默认以 uid 3000 运行，但命名卷挂载点归 root，写不了 `store`/`logs`，broker 启动失败 | 本地 compose 设 `user: "0:0"`；生产用初始化容器 chown 卷；`mqadmin` 用绝对路径调用 |
| 15 | Proxy 默认 `grpcServerPort=8081`，与宿主映射的 18081 不一致；客户端建会话后会切到 8081，宿主机上没有该端口 | `docker/rocketmq/rmq-proxy.json` 设 `grpcServerPort=18081`，容器内外端口一致 |

## 14. 明确不做的范围

- 前端界面（用 curl / 压测脚本验证）
- 选座可视化（座位图用 JSON 接口返回）
- 退改签流程（只保留 REFUNDED 状态枚举，不实现完整流程）
- 优惠券、会员等级、积分
- Redisson 的 `RRateLimiter`（限流统一归 Sentinel）、布隆过滤器、`RLocalCachedMap`（本地缓存）
- Redisson 集群模式 / 哨兵模式（单机 Redis 足够，不引入集群运维复杂度）
- k8s / Helm / CI-CD
- 分库分表、读写分离
- Testcontainers
- 邮件/SMS 真实发送（notification 只打日志 + 写 Redis）
- 生产级密钥管理（配置明文，仅演示结构）
- RocketMQ 集群 / 事务消息 / 用 RocketMQ 替换 Kafka——只用它的定时消息与消费重试/DLQ

## 15. 版本与事实核实记录

设计阶段提出的 10 项存疑，已逐项核实完毕。**全部结论来自实际 HTTP 查询或源码，不是凭记忆填写。**

### 已核实

| # | 问题 | 结论 | 证据 |
|---|---|---|---|
| 1 | Spring Cloud ↔ Spring Boot 对应 | SC 2025.0.x → **Boot 3.5.x** | `spring-cloud-commons:4.3.3` 的 POM 里构建基线是 `spring-boot:3.5.15` |
| 2 | SCA starter 坐标 | 6 个坐标全部存在 | `spring-cloud-starter-alibaba-{nacos-discovery,nacos-config,sentinel,seata}` + `spring-cloud-alibaba-sentinel-gateway` 均 HTTP 200 |
| 3 | micrometer-tracing 版本 | **不手写** | 由 Spring Boot 3.5 BOM 统一管理 |
| 4 | Seata 2.5.0 `undo_log` DDL | 与 1.x **结构完全相同** | gitee `mirrors/Seata` ref `2.5.0`，`script/client/at/db/mysql.sql`。仅两处差异：字符集 `utf8mb4`（1.x 是 `utf8`）、多一行 `ix_log_created` 索引 |
| 5 | 镜像 tag | 见计划 1 的任务 2 | Docker registry v2 API 实测 |
| 6 | Nacos 3.0.3 鉴权 | 控制台鉴权**默认开**，客户端鉴权**默认关**；无内置管理员密码 | nacos.io v3.0 文档 |
| 7 | MyBatis-Plus | **3.5.17**，`mybatis-plus-jsqlparser` 仍需单独引入 | Maven Central |
| 8 | Redisson 与 Netty | **无冲突**。Redisson 3.52.0 传递 Netty `4.1.135.Final`，与 Boot 3.5.16 管理的 `netty.version=4.1.135.Final` 一致 | 2026-10-16 `mvn dependency:tree` 实测 + `spring-boot-dependencies:3.5.16` 的 `netty.version` 属性 |
| 9 | Redisson 是否带入 Lettuce | **不带**。实测依赖树中无 `io.lettuce:lettuce-core`、无 `redis.clients:jedis`；`redisson-spring-data-35:3.52.0` 正确对位 Boot 3.5 | 2026-10-16 `mvn dependency:tree` 实测 |
| 10 | 延迟队列精度 | 无官方文档说明；源码显示按队首到期时间定时，tick 在 10–100ms 量级 | Redisson 源码 `RedissonDelayedQueue` / `ServiceManager` |

### 核实过程中推翻的两个原设计

**① Redisson 版本：4.8.0 → 3.52.0。** 原设计只写了"Redisson 3.x"，若按"用最新版"的思路选 4.8.0，会把项目带上 Spring Boot 4 线——4.8.0 的 starter 携带 `redisson-spring-data-41`，对位 Boot 4.1。3.52.0 是 3.x 线最后一版，也是唯一携带 `redisson-spring-data-35`（对位 Boot 3.5）的版本。

**② 延迟队列：`RDelayedQueue` → `RReliableQueue`。**（**已于 2026-10-23 被 plan 8 取代** —— `RReliableQueue` 是 PRO 功能，社区版不可用，现改由 RocketMQ 定时消息接管。）`RDelayedQueue` 在 3.52.0 中已 `@Deprecated`（3.52.0 的 jar 中该 class 带 `Deprecated: true` 属性）。替代品 `RReliableQueue` 同时提供延迟可见、手动确认、死信队列、幂等去重，反而比原方案更贴合需求。

### 仍需实测（不是查得到的事实，只能跑出来）

1. ~~Redisson 传递进来的 Netty 版本与 Spring Boot BOM 是否冲突~~ —— **已于 2026-10-16 实测，无冲突**
2. ~~`RReliableQueue` 的 `setConfig` / `setConfigIfAbsent` 在队列已存在时的实际生效行为~~ —— 已作废：社区版不可用，plan 8 改用 RocketMQ
3. Seata 2.5.0 与 Boot 3.5 的实际适配（SCA 声明支持，真实踩坑另计）
4. 各镜像在国内加速器下的实际拉取速度

### 2026-10-23 追加：引入 RocketMQ（plan 8）

- **范围**：只用 RocketMQ 5.x 接管订单超时关单的定时触发。Kafka 的业务事件总线与日志管道保持不变。
- **版本**：`apache/rocketmq:5.3.2`（broker + proxy 同容器）、`rocketmq-client-java:5.2.2`（gRPC，shaded）。
- **事实核实**：
  1. 5.x 定时消息用绝对毫秒时间戳 `setDeliveryTimestamp`，不是延迟秒数；默认最大 24 小时。
  2. 定时消息的 topic 必须是 `message.type=DELAY`，用 `mqadmin updateTopic -a +message.type=DELAY` 创建。
  3. RocketMQ topic 名只允许 `[%a-zA-Z0-9_-]`，不能沿用 Kafka 的点分命名。
  4. 5.x gRPC 客户端连 Proxy 的 8081，不是 broker 的 10911；宿主机映射到 18081 以避开 user-service。
  5. `PushConsumerBuilder` 没有 `maxAttempts`，消费重试次数在 Broker 的消费组配置里（`updateSubGroup -r`）。
- **推翻的历史结论**：§15「延迟队列：`RDelayedQueue` → `RReliableQueue`」已作废。`RReliableQueue` 在 Redisson 社区版不可用，实际经历是 `RDelayedQueue + 扫表兜底`；现在由 RocketMQ 定时消息接管精确触发，扫表仍然保留为兜底。
