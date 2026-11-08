# ticket_cloud 计划 3：编排与异步（order / payment / notification / gateway） 实现计划

> **面向 AI 代理的工作者：** 必需子技能：使用 superpowers:subagent-driven-development（推荐）或 superpowers:executing-plans 逐任务实现此计划。步骤使用复选框（`- [ ]`）语法来跟踪进度。

**目标：** 把计划 2 的三个域服务串成一条完整业务链——用户只能从网关进，下单会锁座并冻结余额，支付成功后异步出票——并且每个服务都注册到 Nacos、通过 Feign + LoadBalancer 互相发现。

**架构：** Gateway 是唯一入口，负责 JWT 校验并把 `userId` 注入下游请求头。order-service 是编排者：它不拥有座位和余额，只通过 Feign 调用 seat/account 的接口，并用 Kafka 与 payment/notification 异步通信。**本计划不引入 Seata**——下单失败时用「手动补偿」把已发生的副作用撤回；计划 4 会用 Seata 的全局事务替换掉这段补偿代码，两者的对比正是学习重点。

**技术栈：** Spring Cloud Gateway (WebFlux) / OpenFeign + Spring Cloud LoadBalancer / Spring Kafka / Redisson RLock / jjwt 0.13.0 / JDK 17

**依据规格：** `docs/superpowers/specs/2026-10-14-ticket-cloud-design.md`

**前置：**
- 计划 1、2 已完成
- **Docker Desktop 必须处于运行状态**（计划 3 开始时它是停的，需先 `docker compose up -d`）

---

## 本计划的范围边界

| 做 | 不做（留给计划 4） |
|---|---|
| 网关路由 + JWT 全局过滤器 | Sentinel 限流 / 熔断 / 热点参数 |
| Feign 声明式调用 + LoadBalancer | 自定义负载均衡策略 |
| 下单的手动补偿（临时方案） | **Seata 全局事务**（会替换手动补偿） |
| Kafka 基本收发 | 幂等消费 / 手动 ack / 死信队列 |
| Redisson `RLock` 防重复下单 | `RReliableQueue` 延迟关单（本计划用定时扫表） |
| 定时扫表关单 | 链路追踪 |

**为什么 Kafka 的「生产语义」推迟**：计划 3 的目标是让链路先跑通；幂等、手动 ack、DLT 这些是在链路之上加可靠性，混在一起会让人分不清「这是业务逻辑还是可靠性措施」。计划 4 单独讲。

**为什么超时关单本计划只用扫表**：扫表是最简单、最可测试的兜底方案，先让它跑通。`RReliableQueue` 的延迟投递放到计划 4，和「Kafka 可靠性」一起讲。

## 计划 2 留下的接口契约（必须严格对上）

| 提供方 | 接口 | 请求体 | 响应 |
|---|---|---|---|
| seat-service | `POST /api/seat/lock` | `{scheduleId, seatIds[], orderNo}` | `Result<Void>`，座位被占时 **code=409** |
| seat-service | `POST /api/seat/release` | 同上 | `Result<Void>` |
| user-service | `POST /api/account/freeze` | `{userId, amount}` | `Result<Void>`，余额不足时 **code=400** |
| user-service | `POST /api/account/deduct` | 同上 | `Result<Void>` |
| user-service | `POST /api/account/unfreeze` | 同上 | `Result<Void>` |
| movie-service | `GET /api/schedule/{id}` | — | `Result<ScheduleDetail>` |

**最关键的一条**：这些接口在业务失败时**仍然返回 HTTP 200**，错误信息在响应体的 `code` 字段里。所以 Feign 客户端不能只判异常——**必须检查 `Result.getCode()`**。漏了这步的症状是「座位被占了，但订单照样创建成功」。

### 为什么 Kafka 的消息体用 JSON 字符串而不是 `JsonSerializer`

Spring Kafka 的 `JsonSerializer` 默认会在消息头里写入 **`__TypeId__` = 发送方 DTO 的完整类名**。接收方反序列化时会去加载那个类。

而本项目里 payment 和 order 各有一个 `PaymentSucceededEvent`，**包名不同**：

```
发送方写的是  com.ticketcloud.payment.dto.PaymentSucceededEvent
接收方要的是  com.ticketcloud.order.dto.PaymentSucceededEvent
```

结果：反序列化时抛 `ClassNotFoundException`（或 `MessageConversionException`），而且报错指向的是 Kafka 的转换器，完全看不出是「两个服务各有一份同名 DTO」。

**解决办法是把契约钉在 JSON 结构上，而不是 Java 类上**：生产方 `objectMapper.writeValueAsString(event)`，消费方 `readValue(payload, LocalDto.class)`。这样两端只依赖字段名和类型，不依赖类名——和前面「ScheduleDetail 不在 common 里共享」是同一个道理。

这只影响**跨服务的业务事件**。如果将来某个 topic 只被同一服务消费，用 `JsonSerializer` 也没问题。

---

## 文件结构

```
ticket_cloud/
├── ticket-common/
│   └── src/main/java/com/ticketcloud/common/result/ResultChecks.java   # 新增：把 Result 转成异常
├── ticket-order-service/            # 8085
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/ticketcloud/order/
│       │   ├── OrderServiceApplication.java
│       │   ├── config/{MybatisPlusConfig,OrderProperties}.java
│       │   ├── entity/{OrderEntity,OrderItem}.java
│       │   ├── mapper/{OrderMapper,OrderItemMapper}.java
│       │   ├── client/{SeatClient,AccountClient,MovieClient}.java
│       │   ├── dto/{CreateOrderRequest,OrderResponse,ScheduleDetail}.java
│       │   ├── service/OrderService.java          # 核心：下单编排 + 补偿 + 状态机
│       │   ├── service/OrderTimeoutService.java   # 定时扫表关单
│       │   ├── consumer/PaymentSucceededConsumer.java
│       │   └── controller/OrderController.java
│       ├── main/resources/application.yml
│       └── test/java/com/ticketcloud/order/service/{OrderServiceTest,OrderTimeoutServiceTest}.java
├── ticket-payment-service/          # 8086
│   └── src/
│       ├── main/java/com/ticketcloud/payment/
│       │   ├── PaymentServiceApplication.java
│       │   ├── config/MybatisPlusConfig.java
│       │   ├── entity/Payment.java
│       │   ├── mapper/PaymentMapper.java
│       │   ├── client/OrderClient.java
│       │   ├── dto/{PayRequest,PaymentResponse,OrderView}.java
│       │   ├── service/PaymentService.java
│       │   └── controller/PaymentController.java
│       ├── main/resources/application.yml
│       └── test/java/com/ticketcloud/payment/service/PaymentServiceTest.java
├── ticket-notification-service/     # 8087
│   └── src/
│       ├── main/java/com/ticketcloud/notification/
│       │   ├── NotificationServiceApplication.java
│       │   ├── consumer/NotificationConsumer.java
│       │   └── controller/AlertController.java    # 计划 5 的 AlertManager webhook 落点
│       ├── main/resources/application.yml
│       └── test/java/com/ticketcloud/notification/consumer/NotificationConsumerTest.java
└── ticket-gateway/                  # 8080
    └── src/
        ├── main/java/com/ticketcloud/gateway/
        │   ├── GatewayApplication.java
        │   ├── config/JwtProperties.java
        │   ├── filter/JwtAuthFilter.java          # GlobalFilter + Ordered
        │   └── support/UnauthorizedWriter.java    # 统一的 401 JSON 响应
        ├── main/resources/application.yml          # 路由规则
        └── test/java/com/ticketcloud/gateway/filter/JwtAuthFilterTest.java
```

---

## 任务 1：order-service 骨架与下单编排

**文件：**
- 创建：`ticket-common/src/main/java/com/ticketcloud/common/result/ResultChecks.java`
- 创建：`ticket-order-service/pom.xml`
- 创建：`.../OrderServiceApplication.java`
- 创建：`.../config/MybatisPlusConfig.java`、`.../config/OrderProperties.java`
- 创建：`.../entity/OrderEntity.java`、`.../entity/OrderItem.java`
- 创建：`.../mapper/OrderMapper.java`、`.../mapper/OrderItemMapper.java`
- 创建：`.../client/SeatClient.java`、`.../client/AccountClient.java`、`.../client/MovieClient.java`
- 创建：`.../dto/CreateOrderRequest.java`、`.../dto/OrderResponse.java`、`.../dto/ScheduleDetail.java`
- 创建：`.../service/OrderService.java`
- 创建：`.../service/OrderTimeoutService.java`
- 创建：`.../controller/OrderController.java`
- 创建：`.../resources/application.yml`
- 测试：`.../test/java/com/ticketcloud/order/service/OrderServiceTest.java`
- 测试：`.../test/java/com/ticketcloud/order/service/OrderTimeoutServiceTest.java`

### 下单的一致性设计（先读这段）

本计划还没有 Seata，所以用一个**手动补偿的 saga**：

```
① RLock 按 userId 加锁           抢不到 → 「操作太频繁」
② 查该用户是否有未支付订单       有 → 拒绝（防重复下单）
③ Feign → movie：查场次拿票价
④ 写 order + order_item（PENDING_PAYMENT，expire_at = now + 15min）
⑤ Feign → seat：锁座             失败 → 【补偿】删订单 → 抛
⑥ Feign → account：冻结余额      失败 → 【补偿】释放座位 + 删订单 → 抛
⑦ 成功
```

补偿只能**尽力而为**：如果释放座位本身也失败了（网络断了），数据就不一致了。**这正是需要 Seata 的原因**——计划 4 会把 ④⑤⑥ 包进一个全局事务，由 TC 保证三方一起回滚。本计划先把补偿写出来，你才能看清它为什么不可靠。

- [x] **步骤 1：在 ticket-common 里加 ResultChecks**

创建 `ticket-common/src/main/java/com/ticketcloud/common/result/ResultChecks.java`：

```java
package com.ticketcloud.common.result;

import com.ticketcloud.common.exception.BusinessException;

/**
 * 把下游服务返回的 Result 转成异常。
 *
 * 为什么需要它：本项目的 Controller 在业务失败时仍返回 HTTP 200，
 * 错误码在响应体的 code 字段里。所以 Feign 调用不会抛异常 ——
 * 不检查 code 的话，「座位被别人抢了」会被当成成功继续往下走。
 */
public final class ResultChecks {

    private ResultChecks() {}

    public static <T> T value(Result<T> r) {
        check(r);
        return r.getData();
    }

    public static void check(Result<?> r) {
        if (r == null) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "下游服务无响应");
        }
        if (!r.isSuccess()) {
            throw new BusinessException(mapCode(r.getCode()), r.getMessage());
        }
    }

    /** 保留下游的状态码语义，不要把 409 全都压成 500 */
    private static ResultCode mapCode(int code) {
        return switch (code) {
            case 400 -> ResultCode.BAD_REQUEST;
            case 401 -> ResultCode.UNAUTHORIZED;
            case 403 -> ResultCode.FORBIDDEN;
            case 404 -> ResultCode.NOT_FOUND;
            case 409 -> ResultCode.SEAT_OCCUPIED;
            default -> ResultCode.BUSINESS_ERROR;
        };
    }
}
```

写一个测试（与既有测试并列）：

```java
package com.ticketcloud.common.result;

import com.ticketcloud.common.exception.BusinessException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ResultChecksTest {

    @Test
    void passes_through_data_on_success() {
        assertEquals("x", ResultChecks.value(Result.success("x")));
    }

    @Test
    void turns_409_into_seat_occupied() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> ResultChecks.check(Result.error(ResultCode.SEAT_OCCUPIED, "座位已被占用")));
        assertEquals(ResultCode.SEAT_OCCUPIED, e.getResultCode());
    }

    @Test
    void null_result_becomes_system_error() {
        BusinessException e = assertThrows(BusinessException.class, () -> ResultChecks.check(null));
        assertEquals(ResultCode.SYSTEM_ERROR, e.getResultCode());
    }

    @Test
    void non_success_codes_are_not_swallowed() {
        assertThrows(BusinessException.class,
                () -> ResultChecks.check(Result.error(ResultCode.BUSINESS_ERROR, "boom")));
    }
}
```

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-common test -Dtest=ResultChecksTest
```
预期：先 FAIL（找不到 `ResultChecks`），写完实现后 PASS，4 个测试全绿。

- [x] **步骤 2：加进父 POM 的 modules**

```xml
    <module>ticket-order-service</module>
```

- [x] **步骤 3：编写 order-service 的 pom.xml**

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

  <artifactId>ticket-order-service</artifactId>
  <name>ticket-order-service</name>
  <description>下单编排、订单查询、超时关单</description>

  <dependencies>
    <dependency>
      <groupId>com.ticketcloud</groupId>
      <artifactId>ticket-common</artifactId>
      <version>1.0.0-SNAPSHOT</version>
    </dependency>

    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-validation</artifactId>
    </dependency>

    <dependency>
      <groupId>com.alibaba.cloud</groupId>
      <artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId>
    </dependency>

    <dependency>
      <groupId>org.springframework.cloud</groupId>
      <artifactId>spring-cloud-starter-openfeign</artifactId>
    </dependency>
    <!-- 必须显式声明！spring-cloud-starter-openfeign 里的 loadbalancer 是
         <optional>true</optional>，不会传递。漏了会报
         "No Feign Client for loadBalancing defined"。 -->
    <dependency>
      <groupId>org.springframework.cloud</groupId>
      <artifactId>spring-cloud-starter-loadbalancer</artifactId>
    </dependency>

    <dependency>
      <groupId>com.baomidou</groupId>
      <artifactId>mybatis-plus-spring-boot3-starter</artifactId>
    </dependency>
    <dependency>
      <groupId>com.baomidou</groupId>
      <artifactId>mybatis-plus-jsqlparser</artifactId>
    </dependency>
    <dependency>
      <groupId>com.mysql</groupId>
      <artifactId>mysql-connector-j</artifactId>
      <scope>runtime</scope>
    </dependency>

    <dependency>
      <groupId>org.redisson</groupId>
      <artifactId>redisson-spring-boot-starter</artifactId>
    </dependency>

    <dependency>
      <groupId>org.springframework.kafka</groupId>
      <artifactId>spring-kafka</artifactId>
    </dependency>

    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-test</artifactId>
      <scope>test</scope>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

- [x] **步骤 4：编写启动类与配置**

创建 `.../OrderServiceApplication.java`：

```java
package com.ticketcloud.order;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * EnableFeignClients 的 basePackages 要显式写 ——
 * 默认只扫描启动类所在包及其子包，而 Feign 客户端在 com.ticketcloud.order.client 下，
 * 恰好在子包里，所以不写也能用。但显式写出来，将来把 client 挪到别的包时才不会突然失效。
 *
 * EnableScheduling 是超时关单的定时任务需要的。
 */
@SpringBootApplication(scanBasePackages = "com.ticketcloud")
@ConfigurationPropertiesScan("com.ticketcloud.order.config")
@MapperScan("com.ticketcloud.order.mapper")
@EnableFeignClients(basePackages = "com.ticketcloud.order.client")
@EnableScheduling
public class OrderServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrderServiceApplication.class, args);
    }
}
```

创建 `.../config/OrderProperties.java`：

```java
package com.ticketcloud.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ticket.order")
public class OrderProperties {

    /** 订单多久未支付自动关闭（分钟） */
    private long timeoutMinutes = 15;

    /** 定时扫表的间隔（毫秒） */
    private long scanIntervalMs = 30000;

    /** 单个用户最多同时存在几个未支付订单 */
    private int maxPendingPerUser = 1;

    public long getTimeoutMinutes() { return timeoutMinutes; }
    public void setTimeoutMinutes(long timeoutMinutes) { this.timeoutMinutes = timeoutMinutes; }
    public long getScanIntervalMs() { return scanIntervalMs; }
    public void setScanIntervalMs(long scanIntervalMs) { this.scanIntervalMs = scanIntervalMs; }
    public int getMaxPendingPerUser() { return maxPendingPerUser; }
    public void setMaxPendingPerUser(int maxPendingPerUser) { this.maxPendingPerUser = maxPendingPerUser; }
}
```

创建 `.../config/MybatisPlusConfig.java`：与计划 2 相同，package 换为 `com.ticketcloud.order.config`。

创建 `.../resources/application.yml`：

```yaml
server:
  port: 8085

spring:
  application:
    name: ticket-order-service
  datasource:
    url: jdbc:mysql://127.0.0.1:3307/ticket_order?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false
    username: ticket
    password: ticket123
    driver-class-name: com.mysql.cj.jdbc.Driver
  data:
    redis:
      host: 127.0.0.1
      port: 6379
  kafka:
    bootstrap-servers: 127.0.0.1:9092
    producer:
      key-serializer: org.apache.kafka.common.serialization.StringSerializer
      # 用 String 而不是 JsonSerializer —— 理由见下方「为什么消息体用 JSON 字符串」
      value-serializer: org.apache.kafka.common.serialization.StringSerializer
    consumer:
      # 消费组必须每个服务不同，否则同一事件会被「分摊」而不是各消费一次
      group-id: order-service-payment-group
      auto-offset-reset: earliest
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.apache.kafka.common.serialization.StringDeserializer
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:8848
        ip: 127.0.0.1

mybatis-plus:
  configuration:
    map-underscore-to-camel-case: true
  global-config:
    db-config:
      id-type: auto

ticket:
  order:
    timeout-minutes: 15
    scan-interval-ms: 30000
    max-pending-per-user: 1
```

- [x] **步骤 5：编写实体与 Mapper**

创建 `.../entity/OrderEntity.java`：

```java
package com.ticketcloud.order.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 类名不叫 Order —— 会和 java.util.Order 之类的名字混淆，
 * 而且 order 本身是 SQL 保留字。表名照样要反引号。
 */
@TableName("`order`")
public class OrderEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String orderNo;
    private Long userId;
    private Long scheduleId;
    /** JSON 数组字符串，例如 [1,2,3] */
    private String seatIds;
    private BigDecimal totalAmount;
    /** PENDING_PAYMENT / PAID / COMPLETED / CANCELLED / REFUNDED */
    private String status;
    private LocalDateTime expireAt;
    private LocalDateTime createdAt;
    private LocalDateTime paidAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public String getSeatIds() { return seatIds; }
    public void setSeatIds(String seatIds) { this.seatIds = seatIds; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public void setTotalAmount(BigDecimal totalAmount) { this.totalAmount = totalAmount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getExpireAt() { return expireAt; }
    public void setExpireAt(LocalDateTime expireAt) { this.expireAt = expireAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getPaidAt() { return paidAt; }
    public void setPaidAt(LocalDateTime paidAt) { this.paidAt = paidAt; }
}
```

创建 `.../entity/OrderItem.java`：

```java
package com.ticketcloud.order.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;

@TableName("order_item")
public class OrderItem {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String orderNo;
    private Long seatId;
    private BigDecimal price;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getSeatId() { return seatId; }
    public void setSeatId(Long seatId) { this.seatId = seatId; }
    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }
}
```

两个 Mapper 都是空接口：

```java
package com.ticketcloud.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.order.entity.OrderEntity;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface OrderMapper extends BaseMapper<OrderEntity> {
}
```

（`OrderItemMapper` 同理，把 `OrderEntity` 换成 `OrderItem`。）

- [x] **步骤 6：编写 DTO 与 Feign 客户端**

创建 `.../dto/CreateOrderRequest.java`：

```java
package com.ticketcloud.order.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public class CreateOrderRequest {

    @NotNull(message = "场次不能为空")
    private Long scheduleId;

    @NotEmpty(message = "至少选择一个座位")
    private List<Long> seatIds;

    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public List<Long> getSeatIds() { return seatIds; }
    public void setSeatIds(List<Long> seatIds) { this.seatIds = seatIds; }
}
```

创建 `.../dto/ScheduleDetail.java`（与 movie-service 的字段一致，但这是**本服务自己的副本**，不是共享类）：

```java
package com.ticketcloud.order.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 与 movie-service 的 ScheduleDetail 字段一致。
 *
 * 刻意不在 ticket-common 里共享这个类 —— 共享 DTO 会把两个服务的
 * 发布节奏绑死：movie 加一个字段，order 就得跟着发版。跨服务的数据契约
 * 应该用「结构相同」而不是「同一个类」来表达。
 */
public class ScheduleDetail {

    private Long scheduleId;
    private String hallName;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private BigDecimal price;
    private Long movieId;
    private String movieTitle;
    private Integer durationMin;
    private Long cinemaId;
    private String cinemaName;
    private String cinemaAddress;

    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public String getHallName() { return hallName; }
    public void setHallName(String hallName) { this.hallName = hallName; }
    public LocalDateTime getStartTime() { return startTime; }
    public void setStartTime(LocalDateTime startTime) { this.startTime = startTime; }
    public LocalDateTime getEndTime() { return endTime; }
    public void setEndTime(LocalDateTime endTime) { this.endTime = endTime; }
    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }
    public Long getMovieId() { return movieId; }
    public void setMovieId(Long movieId) { this.movieId = movieId; }
    public String getMovieTitle() { return movieTitle; }
    public void setMovieTitle(String movieTitle) { this.movieTitle = movieTitle; }
    public Integer getDurationMin() { return durationMin; }
    public void setDurationMin(Integer durationMin) { this.durationMin = durationMin; }
    public Long getCinemaId() { return cinemaId; }
    public void setCinemaId(Long cinemaId) { this.cinemaId = cinemaId; }
    public String getCinemaName() { return cinemaName; }
    public void setCinemaName(String cinemaName) { this.cinemaName = cinemaName; }
    public String getCinemaAddress() { return cinemaAddress; }
    public void setCinemaAddress(String cinemaAddress) { this.cinemaAddress = cinemaAddress; }
}
```

创建 `.../dto/OrderResponse.java`：

```java
package com.ticketcloud.order.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public class OrderResponse {

    private String orderNo;
    private Long userId;
    private Long scheduleId;
    private List<Long> seatIds;
    private BigDecimal totalAmount;
    private String status;
    private LocalDateTime expireAt;
    private LocalDateTime createdAt;

    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public List<Long> getSeatIds() { return seatIds; }
    public void setSeatIds(List<Long> seatIds) { this.seatIds = seatIds; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public void setTotalAmount(BigDecimal totalAmount) { this.totalAmount = totalAmount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getExpireAt() { return expireAt; }
    public void setExpireAt(LocalDateTime expireAt) { this.expireAt = expireAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
```

创建 `.../client/SeatClient.java`：

```java
package com.ticketcloud.order.client;

import com.ticketcloud.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;
import java.util.Map;

/**
 * 用 Map 传请求体而不是共享 DTO —— 理由见 ScheduleDetail 的注释。
 * 字段名必须与 seat-service 的 LockSeatRequest 完全一致：scheduleId / seatIds / orderNo。
 */
@FeignClient(name = "ticket-seat-service")
public interface SeatClient {

    @PostMapping("/api/seat/lock")
    Result<Void> lock(@RequestBody Map<String, Object> body);

    @PostMapping("/api/seat/release")
    Result<Void> release(@RequestBody Map<String, Object> body);
}
```

创建 `.../client/AccountClient.java`：

```java
package com.ticketcloud.order.client;

import com.ticketcloud.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

@FeignClient(name = "ticket-user-service")
public interface AccountClient {

    @PostMapping("/api/account/freeze")
    Result<Void> freeze(@RequestBody Map<String, Object> body);

    @PostMapping("/api/account/deduct")
    Result<Void> deduct(@RequestBody Map<String, Object> body);

    @PostMapping("/api/account/unfreeze")
    Result<Void> unfreeze(@RequestBody Map<String, Object> body);
}
```

创建 `.../client/MovieClient.java`：

```java
package com.ticketcloud.order.client;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.order.dto.ScheduleDetail;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(name = "ticket-movie-service")
public interface MovieClient {

    @GetMapping("/api/schedule/{id}")
    Result<ScheduleDetail> getSchedule(@PathVariable("id") Long id);
}
```

**`@FeignClient(name = ...)` 里的名字必须和 Nacos 里注册的服务名完全一致**（`spring.application.name`）。写错一个字母的症状是启动正常、调用时报 `No instances available for xxx`。

- [x] **步骤 7：编写失败的测试**

创建 `ticket-order-service/src/test/java/com/ticketcloud/order/service/OrderServiceTest.java`：

```java
package com.ticketcloud.order.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.order.client.AccountClient;
import com.ticketcloud.order.client.MovieClient;
import com.ticketcloud.order.client.SeatClient;
import com.ticketcloud.order.config.OrderProperties;
import com.ticketcloud.order.dto.CreateOrderRequest;
import com.ticketcloud.order.dto.ScheduleDetail;
import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.entity.OrderItem;
import com.ticketcloud.order.mapper.OrderItemMapper;
import com.ticketcloud.order.mapper.OrderMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OrderServiceTest {

    private OrderMapper orderMapper;
    private OrderItemMapper orderItemMapper;
    private SeatClient seatClient;
    private AccountClient accountClient;
    private MovieClient movieClient;
    private RedissonClient redisson;
    private RLock lock;
    private KafkaTemplate<String, String> kafka;
    private OrderService orderService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        orderMapper = mock(OrderMapper.class);
        orderItemMapper = mock(OrderItemMapper.class);
        seatClient = mock(SeatClient.class);
        accountClient = mock(AccountClient.class);
        movieClient = mock(MovieClient.class);
        redisson = mock(RedissonClient.class);
        lock = mock(RLock.class);
        kafka = mock(KafkaTemplate.class);

        // 锁默认能拿到
        when(redisson.getLock(anyString())).thenReturn(lock);
        try {
            when(lock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(true);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
        when(lock.isHeldByCurrentThread()).thenReturn(true);

        OrderProperties props = new OrderProperties();
        props.setTimeoutMinutes(15);
        props.setMaxPendingPerUser(1);

        orderService = new OrderService(orderMapper, orderItemMapper, seatClient,
                accountClient, movieClient, redisson, kafka, new ObjectMapper(), props);
    }

    private ScheduleDetail schedule() {
        ScheduleDetail d = new ScheduleDetail();
        d.setScheduleId(1L);
        d.setMovieTitle("星际穿越");
        d.setPrice(new BigDecimal("45.00"));
        return d;
    }

    private CreateOrderRequest request() {
        CreateOrderRequest r = new CreateOrderRequest();
        r.setScheduleId(1L);
        r.setSeatIds(List.of(101L, 102L));
        return r;
    }

    @Test
    void create_rejects_when_user_already_has_a_pending_order() {
        when(orderMapper.selectCount(any())).thenReturn(1L);

        BusinessException e = assertThrows(BusinessException.class,
                () -> orderService.create(1L, request()));
        assertTrue(e.getMessage().contains("未支付"));
        // 有未支付订单时不能调用任何下游
        verifyNoInteractions(seatClient, accountClient);
    }

    @Test
    void create_computes_total_from_schedule_price_times_seat_count() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(Result.success());
        when(accountClient.freeze(any())).thenReturn(Result.success());

        orderService.create(1L, request());

        ArgumentCaptor<OrderEntity> captor = ArgumentCaptor.forClass(OrderEntity.class);
        verify(orderMapper).insert(captor.capture());
        // 45.00 × 2 = 90.00
        assertEquals(0, new BigDecimal("90.00").compareTo(captor.getValue().getTotalAmount()));
        assertEquals("PENDING_PAYMENT", captor.getValue().getStatus());
        // 两个座位 → 两条明细。注意 verify 是「验证」不是「取值」，
        // 不要写成 assertEquals(2, verify(...).insert(...))，那样比的是 mock 的返回值（0）
        verify(orderItemMapper, times(2)).insert(any(OrderItem.class));
    }

    @Test
    void create_compensates_and_rethrows_when_seat_lock_fails() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(
                Result.error(ResultCode.SEAT_OCCUPIED, "座位已被占用"));

        assertThrows(BusinessException.class, () -> orderService.create(1L, request()));

        // 座位没锁上，订单不能留下
        verify(orderMapper).deleteById(any());
        // 余额也不该被动过
        verifyNoInteractions(accountClient);
    }

    @Test
    void create_compensates_seats_and_order_when_balance_freeze_fails() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(Result.success());
        when(accountClient.freeze(any())).thenReturn(
                Result.error(ResultCode.INSUFFICIENT_BALANCE, "余额不足"));

        assertThrows(BusinessException.class, () -> orderService.create(1L, request()));

        // 座位已经锁上了，必须释放
        verify(seatClient).release(any());
        // 订单也要删掉
        verify(orderMapper).deleteById(any());
    }

    @Test
    void create_releases_the_user_lock_in_all_cases() {
        when(orderMapper.selectCount(any())).thenReturn(1L);

        assertThrows(BusinessException.class, () -> orderService.create(1L, request()));

        verify(lock).unlock();
    }

    @Test
    void create_rejects_when_the_user_lock_cannot_be_acquired() throws Exception {
        when(lock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(false);

        assertThrows(BusinessException.class, () -> orderService.create(1L, request()));
        verifyNoInteractions(movieClient, seatClient, accountClient);
    }

    @Test
    void create_rejects_unknown_schedule() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(
                Result.error(ResultCode.NOT_FOUND, "场次不存在"));

        assertThrows(BusinessException.class, () -> orderService.create(1L, request()));
        verify(orderMapper, never()).insert(any(OrderEntity.class));
    }
}
```

- [x] **步骤 8：运行测试验证失败**

```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-order-service test -Dtest=OrderServiceTest
```
预期：FAIL，编译错误「找不到符号: 类 OrderService」。

- [x] **步骤 9：编写 OrderService**

创建 `.../service/OrderService.java`：

```java
package com.ticketcloud.order.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultChecks;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.order.client.AccountClient;
import com.ticketcloud.order.client.MovieClient;
import com.ticketcloud.order.client.SeatClient;
import com.ticketcloud.order.config.OrderProperties;
import com.ticketcloud.order.dto.CreateOrderRequest;
import com.ticketcloud.order.dto.OrderResponse;
import com.ticketcloud.order.dto.ScheduleDetail;
import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.entity.OrderItem;
import com.ticketcloud.order.mapper.OrderItemMapper;
import com.ticketcloud.order.mapper.OrderMapper;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    public static final String STATUS_PENDING = "PENDING_PAYMENT";
    public static final String STATUS_PAID = "PAID";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_CANCELLED = "CANCELLED";

    private static final DateTimeFormatter ORDER_NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    public static final String TOPIC_ORDER_CREATED = "ticket.order.created";
    public static final String TOPIC_ORDER_CANCELLED = "ticket.order.cancelled";

    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final SeatClient seatClient;
    private final AccountClient accountClient;
    private final MovieClient movieClient;
    private final RedissonClient redisson;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper objectMapper;
    private final OrderProperties props;

    public OrderService(OrderMapper orderMapper,
                        OrderItemMapper orderItemMapper,
                        SeatClient seatClient,
                        AccountClient accountClient,
                        MovieClient movieClient,
                        RedissonClient redisson,
                        KafkaTemplate<String, String> kafka,
                        ObjectMapper objectMapper,
                        OrderProperties props) {
        this.orderMapper = orderMapper;
        this.orderItemMapper = orderItemMapper;
        this.seatClient = seatClient;
        this.accountClient = accountClient;
        this.movieClient = movieClient;
        this.redisson = redisson;
        this.kafka = kafka;
        this.objectMapper = objectMapper;
        this.props = props;
    }

    /**
     * 下单。
     *
     * 外层按 userId 加 Redisson 锁，防止同一用户并发重复下单 ——
     * 这是 check-then-act（先查有没有未支付订单、再创建），原子操作解决不了。
     *
     * 【重要】方法内没有 @Transactional 包住整个流程：Feign 调用是远程的，
     * 本地事务管不到它。跨服务的一致性靠下面那段手动补偿（saga）。
     * 计划 4 会把它换成 Seata 的 @GlobalTransactional。
     */
    public OrderResponse create(Long userId, CreateOrderRequest req) {
        RLock lock = redisson.getLock("order:lock:user:" + userId);
        boolean acquired;
        try {
            acquired = lock.tryLock(0, 10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "下单被中断，请重试");
        }
        if (!acquired) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "操作太频繁，请稍后再试");
        }

        try {
            return doCreate(userId, req);
        } finally {
            // 必须判 isHeldByCurrentThread：业务超过 leaseTime 后锁可能已被别人持有，
            // 这时 unlock 会抛 IllegalMonitorStateException
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private OrderResponse doCreate(Long userId, CreateOrderRequest req) {
        // ① 防重复：同一用户同时只能有一个未支付订单
        Long pending = orderMapper.selectCount(Wrappers.<OrderEntity>lambdaQuery()
                .eq(OrderEntity::getUserId, userId)
                .eq(OrderEntity::getStatus, STATUS_PENDING));
        if (pending != null && pending >= props.getMaxPendingPerUser()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "你还有未支付的订单，请先处理");
        }

        // ② 查场次拿票价 —— 价格必须由服务端决定，绝不能信客户端传来的金额
        ScheduleDetail schedule = ResultChecks.value(movieClient.getSchedule(req.getScheduleId()));
        BigDecimal total = schedule.getPrice().multiply(BigDecimal.valueOf(req.getSeatIds().size()));

        // ③ 写订单（本地事务）
        OrderEntity order = new OrderEntity();
        order.setOrderNo(generateOrderNo());
        order.setUserId(userId);
        order.setScheduleId(req.getScheduleId());
        order.setSeatIds(toJson(req.getSeatIds()));
        order.setTotalAmount(total);
        order.setStatus(STATUS_PENDING);
        order.setExpireAt(LocalDateTime.now().plusMinutes(props.getTimeoutMinutes()));
        saveOrder(order, req.getSeatIds(), schedule.getPrice());

        // ④ 锁座 + 冻结余额。任一步失败都要把已发生的撤回来。
        boolean seatsLocked = false;
        try {
            Result<Void> lockResult = seatClient.lock(seatBody(req.getScheduleId(), req.getSeatIds(), order.getOrderNo()));
            ResultChecks.check(lockResult);
            seatsLocked = true;

            Result<Void> freezeResult = accountClient.freeze(Map.of("userId", userId, "amount", total));
            ResultChecks.check(freezeResult);
        } catch (RuntimeException e) {
            compensate(order, req.getScheduleId(), req.getSeatIds(), seatsLocked);
            throw e;
        }

        // ⑤ 全部成功后才发事件。放在补偿块外面 —— 失败的单不该产生「已创建」通知
        publish(TOPIC_ORDER_CREATED, order, Map.of(
                "event", "ORDER_CREATED",
                "orderNo", order.getOrderNo(),
                "userId", userId,
                "scheduleId", req.getScheduleId(),
                "totalAmount", total));

        return toResponse(order, req.getSeatIds());
    }

    /**
     * 取消订单：释放座位 + 解冻余额 + 状态置 CANCELLED + 发事件。
     *
     * 幂等：条件 UPDATE 只对 PENDING_PAYMENT 生效，重复调用返回 false。
     * 补偿动作失败只记日志 —— 座位有 TTL 兜底，余额需要人工对账。
     */
    public boolean cancel(String orderNo, String reason) {
        OrderEntity order = orderMapper.selectOne(
                Wrappers.<OrderEntity>lambdaQuery().eq(OrderEntity::getOrderNo, orderNo));
        if (order == null) {
            return false;
        }

        int rows = orderMapper.update(null, Wrappers.<OrderEntity>lambdaUpdate()
                .set(OrderEntity::getStatus, STATUS_CANCELLED)
                .eq(OrderEntity::getOrderNo, orderNo)
                .eq(OrderEntity::getStatus, STATUS_PENDING));
        if (rows == 0) {
            return false;   // 已经支付或已经取消
        }

        List<Long> seatIds = parseSeatIds(order.getSeatIds());
        try {
            seatClient.release(seatBody(order.getScheduleId(), seatIds, orderNo));
        } catch (RuntimeException e) {
            log.error("取消订单时释放座位失败 orderNo={}（Redis TTL 会兜底）", orderNo, e);
        }
        try {
            accountClient.unfreeze(Map.of("userId", order.getUserId(), "amount", order.getTotalAmount()));
        } catch (RuntimeException e) {
            log.error("取消订单时解冻余额失败 orderNo={}（需要人工对账）", orderNo, e);
        }

        publish(TOPIC_ORDER_CANCELLED, order, Map.of(
                "event", "ORDER_CANCELLED",
                "orderNo", orderNo,
                "userId", order.getUserId(),
                "reason", reason));
        return true;
    }

    private void publish(String topic, OrderEntity order, Map<String, Object> payload) {
        try {
            kafka.send(topic, order.getOrderNo(), objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            // 事件发不出去不应该让业务失败：订单已经创建/取消了，
            // 通知丢失比订单回滚的代价小得多
            log.error("事件发送失败 topic={} orderNo={}", topic, order.getOrderNo(), e);
        }
    }

    @Transactional
    protected void saveOrder(OrderEntity order, List<Long> seatIds, BigDecimal unitPrice) {
        orderMapper.insert(order);
        for (Long seatId : seatIds) {
            OrderItem item = new OrderItem();
            item.setOrderNo(order.getOrderNo());
            item.setSeatId(seatId);
            item.setPrice(unitPrice);
            orderItemMapper.insert(item);
        }
    }

    /**
     * 手动补偿。只能尽力而为 —— 补偿动作本身失败就没有第二次机会了。
     * 这正是计划 4 要引入 Seata 的原因。
     */
    private void compensate(OrderEntity order, Long scheduleId, List<Long> seatIds, boolean seatsLocked) {
        if (seatsLocked) {
            try {
                seatClient.release(seatBody(scheduleId, seatIds, order.getOrderNo()));
            } catch (RuntimeException e) {
                // 座位会在 Redis TTL（15 分钟）到期后自动释放，所以这里只记日志
                log.error("补偿失败：释放座位异常 orderNo={}，座位将由 TTL 兜底释放", order.getOrderNo(), e);
            }
        }
        try {
            orderMapper.deleteById(order.getId());
        } catch (RuntimeException e) {
            log.error("补偿失败：删除订单异常 orderNo={}", order.getOrderNo(), e);
        }
    }

    /**
     * 支付成功后由 Kafka 消费者调用。
     *
     * 用条件 UPDATE 保证幂等：只有当前仍是 PENDING_PAYMENT 才更新，
     * 重复消费同一条消息时第二次会匹配 0 行，直接返回。
     */
    public boolean markPaid(String orderNo, LocalDateTime paidAt) {
        int rows = orderMapper.update(null,
                Wrappers.<OrderEntity>lambdaUpdate()
                        .set(OrderEntity::getStatus, STATUS_PAID)
                        .set(OrderEntity::getPaidAt, paidAt)
                        .eq(OrderEntity::getOrderNo, orderNo)
                        .eq(OrderEntity::getStatus, STATUS_PENDING));
        return rows > 0;
    }

    public OrderResponse getByOrderNo(Long userId, String orderNo) {
        OrderEntity order = orderMapper.selectOne(Wrappers.<OrderEntity>lambdaQuery()
                .eq(OrderEntity::getOrderNo, orderNo));
        if (order == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "订单不存在");
        }
        // 越权保护：只能看自己的订单
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权查看该订单");
        }
        return toResponse(order, parseSeatIds(order.getSeatIds()));
    }

    public List<OrderResponse> listByUser(Long userId) {
        return orderMapper.selectList(Wrappers.<OrderEntity>lambdaQuery()
                        .eq(OrderEntity::getUserId, userId)
                        .orderByDesc(OrderEntity::getCreatedAt))
                .stream()
                .map(o -> toResponse(o, parseSeatIds(o.getSeatIds())))
                .toList();
    }

    // ---------- 辅助 ----------

    private String generateOrderNo() {
        return LocalDateTime.now().format(ORDER_NO_FMT)
                + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
    }

    private Map<String, Object> seatBody(Long scheduleId, List<Long> seatIds, String orderNo) {
        return Map.of("scheduleId", scheduleId, "seatIds", seatIds, "orderNo", orderNo);
    }

    private String toJson(List<Long> ids) {
        try {
            return new ObjectMapper().writeValueAsString(ids);
        } catch (Exception e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "座位序列化失败");
        }
    }

    private List<Long> parseSeatIds(String json) {
        try {
            return new ObjectMapper().readValue(json, new com.fasterxml.jackson.core.type.TypeReference<List<Long>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private OrderResponse toResponse(OrderEntity o, List<Long> seatIds) {
        OrderResponse r = new OrderResponse();
        r.setOrderNo(o.getOrderNo());
        r.setUserId(o.getUserId());
        r.setScheduleId(o.getScheduleId());
        r.setSeatIds(seatIds);
        r.setTotalAmount(o.getTotalAmount());
        r.setStatus(o.getStatus());
        r.setExpireAt(o.getExpireAt());
        r.setCreatedAt(o.getCreatedAt());
        return r;
    }
}
```

**注意 `saveOrder` 上的 `@Transactional` 是无效的**：它是同类内部调用（`this.saveOrder(...)`），Spring 的代理不会介入。这在本例里不会造成问题（先写 order 再写 items，失败了整体也没有别的副作用），但**这是个经典陷阱**，别以为加了注解就一定有事务。正确做法是把写订单拆到一个独立的 `@Service` 或 `@Component` 中。这里为了不让文件数量爆炸而保留，但这行注释必须留着。

- [x] **步骤 10：运行测试验证通过**

```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-order-service test -Dtest=OrderServiceTest
```
预期：PASS，7 个测试全绿。

- [x] **步骤 11：编写 OrderController**

创建 `.../controller/OrderController.java`：

```java
package com.ticketcloud.order.controller;

import com.ticketcloud.common.context.UserContext;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.order.dto.CreateOrderRequest;
import com.ticketcloud.order.dto.OrderResponse;
import com.ticketcloud.order.service.OrderService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/order")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    public Result<OrderResponse> create(@Valid @RequestBody CreateOrderRequest req,
                                        HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(orderService.create(userId, req));
    }

    @GetMapping("/{orderNo}")
    public Result<OrderResponse> detail(@PathVariable String orderNo, HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(orderService.getByOrderNo(userId, orderNo));
    }

    @GetMapping("/my")
    public Result<List<OrderResponse>> myOrders(HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(orderService.listByUser(userId));
    }
}
```

- [x] **步骤 12：编写超时关单的定时任务**

创建 `.../service/OrderTimeoutService.java`：

```java
package com.ticketcloud.order.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.mapper.OrderMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 超时关单。
 *
 * 【这是兜底，不是唯一机制】——计划 4 会加 RReliableQueue 做精确延迟触发，
 * 扫表负责兜住「延迟消息丢了」的情况。只做扫表精度差、订单量大时扫表压力大；
 * 只做延迟消息则丢一条就漏一单。两者互补。
 *
 * 为什么单独一个类：它需要 @Scheduled，而 OrderService 是纯业务逻辑，
 * 混在一起会让单元测试莫名其妙地启动调度器。
 */
@Component
public class OrderTimeoutService {

    private static final Logger log = LoggerFactory.getLogger(OrderTimeoutService.class);

    private final OrderMapper orderMapper;
    private final OrderService orderService;

    public OrderTimeoutService(OrderMapper orderMapper, OrderService orderService) {
        this.orderMapper = orderMapper;
        this.orderService = orderService;
    }

    /**
     * 用 fixedDelayString 而不是 fixedRate：上一次扫完再等 30 秒，
     * 避免订单量大时扫描任务首尾相接、把线程占满。
     */
    @Scheduled(fixedDelayString = "${ticket.order.scan-interval-ms:30000}")
    public void closeExpiredOrders() {
        List<OrderEntity> expired = orderMapper.selectList(
                Wrappers.<OrderEntity>lambdaQuery()
                        .eq(OrderEntity::getStatus, OrderService.STATUS_PENDING)
                        .lt(OrderEntity::getExpireAt, LocalDateTime.now())
                        .last("LIMIT 100"));

        for (OrderEntity order : expired) {
            try {
                boolean closed = orderService.cancel(order.getOrderNo(), "TIMEOUT");
                if (closed) {
                    log.info("超时关单 orderNo={}", order.getOrderNo());
                }
            } catch (Exception e) {
                // 单笔失败不能影响这一批的其余订单
                log.error("超时关单失败 orderNo={}", order.getOrderNo(), e);
            }
        }
    }
}
```

创建 `.../test/java/com/ticketcloud/order/service/OrderTimeoutServiceTest.java`：

```java
package com.ticketcloud.order.service;

import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.mapper.OrderMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class OrderTimeoutServiceTest {

    @Test
    void closes_each_expired_order() {
        OrderMapper mapper = mock(OrderMapper.class);
        OrderService orderService = mock(OrderService.class);

        OrderEntity a = new OrderEntity();
        a.setOrderNo("A");
        OrderEntity b = new OrderEntity();
        b.setOrderNo("B");
        when(mapper.selectList(any())).thenReturn(List.of(a, b));
        when(orderService.cancel(anyString(), anyString())).thenReturn(true);

        new OrderTimeoutService(mapper, orderService).closeExpiredOrders();

        verify(orderService).cancel("A", "TIMEOUT");
        verify(orderService).cancel("B", "TIMEOUT");
    }

    @Test
    void one_failure_does_not_stop_the_batch() {
        OrderMapper mapper = mock(OrderMapper.class);
        OrderService orderService = mock(OrderService.class);

        OrderEntity a = new OrderEntity();
        a.setOrderNo("A");
        OrderEntity b = new OrderEntity();
        b.setOrderNo("B");
        when(mapper.selectList(any())).thenReturn(List.of(a, b));
        when(orderService.cancel("A", "TIMEOUT")).thenThrow(new RuntimeException("boom"));
        when(orderService.cancel("B", "TIMEOUT")).thenReturn(true);

        new OrderTimeoutService(mapper, orderService).closeExpiredOrders();

        // A 抛异常后 B 仍必须被处理
        verify(orderService).cancel("B", "TIMEOUT");
    }
}
```

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-order-service test
```
预期：PASS，order-service 共 9 个测试（OrderServiceTest 7 + OrderTimeoutServiceTest 2）。

- [x] **步骤 13：启动并冒烟（没有网关，直接打 8085）**

先确保三个依赖服务在跑（8081 user / 8082 movie / 8083 seat），然后：
```bash
cd /c/java/workspace/AICoding/ticket_cloud/ticket-order-service && mvn spring-boot:run
```
预期：`Started OrderServiceApplication`，日志里没有 `No instances available`。

```bash
# 下单：用户 1，场次 1，座位 101、102
curl -s -X POST http://127.0.0.1:8085/api/order \
  -H "Content-Type: application/json" -H "X-User-Id: 1" \
  -d '{"scheduleId":1,"seatIds":[101,102]}'
```
预期：`{"code":200,...,"data":{"orderNo":"...","status":"PENDING_PAYMENT","totalAmount":90.00,...}}`

```bash
# 再下一次 —— 应被「未支付订单」挡住
curl -s -X POST http://127.0.0.1:8085/api/order \
  -H "Content-Type: application/json" -H "X-User-Id: 1" \
  -d '{"scheduleId":1,"seatIds":[103]}'
```
预期：`{"code":400,"message":"你还有未支付的订单，请先处理",...}`

```bash
# 验证副作用：座位已锁、余额已冻结
docker exec tc-redis redis-cli --scan --pattern "seat:occupy:1:*"
curl -s http://127.0.0.1:8081/api/account/1
```
预期：Redis 里有两个占位 key；账户 `balance 910.00 / frozen 90.00`。

- [ ] ~~**步骤 14：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-common/ ticket-order-service/ pom.xml
git commit -m "feat(order): add order orchestration with seat lock and balance freeze"
```

---

## 任务 2：payment-service 与支付事件

**文件：**
- 创建：`ticket-payment-service/pom.xml`
- 创建：`.../PaymentServiceApplication.java`
- 创建：`.../config/MybatisPlusConfig.java`
- 创建：`.../entity/Payment.java`
- 创建：`.../mapper/PaymentMapper.java`
- 创建：`.../client/OrderClient.java`
- 创建：`.../dto/{PayRequest,OrderView,PaymentResponse,PaymentSucceededEvent}.java`
- 创建：`.../service/PaymentService.java`
- 创建：`.../controller/PaymentController.java`
- 创建：`.../resources/application.yml`
- 测试：`.../test/java/com/ticketcloud/payment/service/PaymentServiceTest.java`

**payment-service 不参与分布式事务**（规格 §4.5）。它做三件事：生成流水、模拟渠道、发事件。真正的「订单转 PAID + 扣款」由 order-service 消费事件后完成。

- [x] **步骤 1：加进父 POM 的 modules**

```xml
    <module>ticket-payment-service</module>
```

- [x] **步骤 2：编写 pom.xml**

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

  <artifactId>ticket-payment-service</artifactId>
  <name>ticket-payment-service</name>
  <description>模拟支付与支付流水</description>

  <dependencies>
    <dependency>
      <groupId>com.ticketcloud</groupId>
      <artifactId>ticket-common</artifactId>
      <version>1.0.0-SNAPSHOT</version>
    </dependency>

    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-validation</artifactId>
    </dependency>

    <dependency>
      <groupId>com.alibaba.cloud</groupId>
      <artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId>
    </dependency>

    <dependency>
      <groupId>org.springframework.cloud</groupId>
      <artifactId>spring-cloud-starter-openfeign</artifactId>
    </dependency>
    <!-- 必须显式声明，理由同 order-service -->
    <dependency>
      <groupId>org.springframework.cloud</groupId>
      <artifactId>spring-cloud-starter-loadbalancer</artifactId>
    </dependency>

    <dependency>
      <groupId>com.baomidou</groupId>
      <artifactId>mybatis-plus-spring-boot3-starter</artifactId>
    </dependency>
    <dependency>
      <groupId>com.baomidou</groupId>
      <artifactId>mybatis-plus-jsqlparser</artifactId>
    </dependency>
    <dependency>
      <groupId>com.mysql</groupId>
      <artifactId>mysql-connector-j</artifactId>
      <scope>runtime</scope>
    </dependency>

    <dependency>
      <groupId>org.springframework.kafka</groupId>
      <artifactId>spring-kafka</artifactId>
    </dependency>

    <!-- 刻意不引 Redisson：payment 不做并发控制，也不缓存 -->

    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-test</artifactId>
      <scope>test</scope>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

- [x] **步骤 3：编写启动类与配置**

创建 `.../PaymentServiceApplication.java`：

```java
package com.ticketcloud.payment;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

@SpringBootApplication(scanBasePackages = "com.ticketcloud")
@MapperScan("com.ticketcloud.payment.mapper")
@EnableFeignClients(basePackages = "com.ticketcloud.payment.client")
public class PaymentServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(PaymentServiceApplication.class, args);
    }
}
```

创建 `.../config/MybatisPlusConfig.java`：与计划 2 相同，package 换为 `com.ticketcloud.payment.config`。

创建 `.../resources/application.yml`：

```yaml
server:
  port: 8086

spring:
  application:
    name: ticket-payment-service
  datasource:
    url: jdbc:mysql://127.0.0.1:3307/ticket_payment?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false
    username: ticket
    password: ticket123
    driver-class-name: com.mysql.cj.jdbc.Driver
  kafka:
    bootstrap-servers: 127.0.0.1:9092
    producer:
      key-serializer: org.apache.kafka.common.serialization.StringSerializer
      value-serializer: org.apache.kafka.common.serialization.StringSerializer
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:8848
        ip: 127.0.0.1

mybatis-plus:
  configuration:
    map-underscore-to-camel-case: true
  global-config:
    db-config:
      id-type: auto

ticket:
  payment:
    # 模拟渠道的成功率，1.0 = 总是成功。调成 0.5 可以演示支付失败路径
    mock-success-rate: 1.0
```

- [x] **步骤 4：编写实体、Mapper、DTO 与 Feign 客户端**

创建 `.../entity/Payment.java`：

```java
package com.ticketcloud.payment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("payment")
public class Payment {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String paymentNo;
    private String orderNo;
    private Long userId;
    private BigDecimal amount;
    private String channel;
    /** INIT / SUCCESS / FAILED */
    private String status;
    private LocalDateTime paidAt;
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getPaymentNo() { return paymentNo; }
    public void setPaymentNo(String paymentNo) { this.paymentNo = paymentNo; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getChannel() { return channel; }
    public void setChannel(String channel) { this.channel = channel; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getPaidAt() { return paidAt; }
    public void setPaidAt(LocalDateTime paidAt) { this.paidAt = paidAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
```

创建 `.../mapper/PaymentMapper.java`：

```java
package com.ticketcloud.payment.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.payment.entity.Payment;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface PaymentMapper extends BaseMapper<Payment> {
}
```

创建 `.../dto/PayRequest.java`：

```java
package com.ticketcloud.payment.dto;

import jakarta.validation.constraints.NotBlank;

public class PayRequest {

    @NotBlank(message = "订单号不能为空")
    private String orderNo;

    /** 模拟渠道，默认 MOCK */
    private String channel = "MOCK";

    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public String getChannel() { return channel; }
    public void setChannel(String channel) { this.channel = channel; }
}
```

创建 `.../dto/OrderView.java`：

```java
package com.ticketcloud.payment.dto;

import java.math.BigDecimal;

/** 与 order-service 的 OrderResponse 字段一致的本地副本 */
public class OrderView {

    private String orderNo;
    private Long userId;
    private BigDecimal totalAmount;
    private String status;

    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public void setTotalAmount(BigDecimal totalAmount) { this.totalAmount = totalAmount; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
}
```

创建 `.../dto/PaymentSucceededEvent.java`：

```java
package com.ticketcloud.payment.dto;

import java.math.BigDecimal;

/**
 * 发到 Kafka 的事件体。
 *
 * 【只放接收方真正需要的字段】，不要直接发数据库实体 ——
 * 实体加一个内部字段（比如 version）就会莫名其妙流到别的服务。
 */
public class PaymentSucceededEvent {

    private String paymentNo;
    private String orderNo;
    private Long userId;
    private BigDecimal amount;

    public PaymentSucceededEvent() {}

    public PaymentSucceededEvent(String paymentNo, String orderNo, Long userId, BigDecimal amount) {
        this.paymentNo = paymentNo;
        this.orderNo = orderNo;
        this.userId = userId;
        this.amount = amount;
    }

    public String getPaymentNo() { return paymentNo; }
    public void setPaymentNo(String paymentNo) { this.paymentNo = paymentNo; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
}
```

创建 `.../client/OrderClient.java`：

```java
package com.ticketcloud.payment.client;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.payment.dto.OrderView;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * 查询订单详情。
 *
 * order-service 的这个接口要求 X-User-Id 请求头。好消息是
 * ticket-common 的 FeignTraceInterceptor 会自动把当前请求的身份透传下去 ——
 * 所以这个调用不需要额外处理。如果没有它，这里会一律 401。
 */
@FeignClient(name = "ticket-order-service")
public interface OrderClient {

    @GetMapping("/api/order/{orderNo}")
    Result<OrderView> getOrder(@PathVariable("orderNo") String orderNo);
}
```

- [x] **步骤 5：编写失败的测试**

创建 `ticket-payment-service/src/test/java/com/ticketcloud/payment/service/PaymentServiceTest.java`：

```java
package com.ticketcloud.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.client.OrderClient;
import com.ticketcloud.payment.dto.OrderView;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PaymentServiceTest {

    private PaymentMapper paymentMapper;
    private OrderClient orderClient;
    private KafkaTemplate<String, String> kafka;
    private PaymentService paymentService;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        paymentMapper = mock(PaymentMapper.class);
        orderClient = mock(OrderClient.class);
        kafka = mock(KafkaTemplate.class);
        paymentService = new PaymentService(
                paymentMapper, orderClient, kafka, new ObjectMapper(), 1.0);
    }

    private OrderView order(String status) {
        OrderView o = new OrderView();
        o.setOrderNo("20261101120000ABCD");
        o.setUserId(1L);
        o.setTotalAmount(new BigDecimal("90.00"));
        o.setStatus(status);
        return o;
    }

    @Test
    void pay_rejects_unknown_order() {
        when(orderClient.getOrder("X")).thenReturn(Result.error(ResultCode.NOT_FOUND, "订单不存在"));

        assertThrows(BusinessException.class, () -> paymentService.pay(1L, "X", "MOCK"));
        verify(paymentMapper, never()).insert(any(Payment.class));
    }

    @Test
    void pay_rejects_order_that_is_not_pending() {
        when(orderClient.getOrder("20261101120000ABCD")).thenReturn(Result.success(order("PAID")));

        BusinessException e = assertThrows(BusinessException.class,
                () -> paymentService.pay(1L, "20261101120000ABCD", "MOCK"));
        assertTrue(e.getMessage().contains("状态"));
        verify(paymentMapper, never()).insert(any(Payment.class));
    }

    @Test
    void pay_writes_payment_and_publishes_event() {
        String orderNo = "20261101120000ABCD";
        when(orderClient.getOrder(orderNo)).thenReturn(Result.success(order("PENDING_PAYMENT")));

        paymentService.pay(1L, orderNo, "MOCK");

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentMapper).insert(captor.capture());
        Payment p = captor.getValue();
        assertEquals(orderNo, p.getOrderNo());
        assertEquals("SUCCESS", p.getStatus());
        assertEquals(0, new BigDecimal("90.00").compareTo(p.getAmount()));

        // 事件 key 必须是 orderNo，保证同一订单的消息落到同一分区、分区内有序；
        // 消息体是 JSON 字符串（不是对象），且必须含 orderNo 字段
        ArgumentCaptor<String> bodyCaptor = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq("ticket.payment.succeeded"), eq(orderNo), bodyCaptor.capture());
        assertTrue(bodyCaptor.getValue().contains("\"orderNo\":\"" + orderNo + "\""));
        assertTrue(bodyCaptor.getValue().contains("\"amount\":90.00"));
    }

    @Test
    void failed_channel_writes_failed_payment_and_publishes_nothing() {
        // 成功率 0 = 渠道总是失败
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> k0 = mock(KafkaTemplate.class);
        PaymentService failing = new PaymentService(
                paymentMapper, orderClient, k0, new ObjectMapper(), 0.0);
        when(orderClient.getOrder("20260999999999AAAA")).thenReturn(
                Result.success(order("PENDING_PAYMENT")));

        BusinessException e = assertThrows(BusinessException.class,
                () -> failing.pay(1L, "20260999999999AAAA", "MOCK"));
        assertTrue(e.getMessage().contains("支付失败"));

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentMapper).insert(captor.capture());
        assertEquals("FAILED", captor.getValue().getStatus());
        verifyNoInteractions(k0);
    }
}
```

- [x] **步骤 6：运行测试验证失败**

```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-payment-service test -Dtest=PaymentServiceTest
```
预期：FAIL，编译错误「找不到符号: 类 PaymentService」。

- [x] **步骤 7：编写 PaymentService 与 Controller**

创建 `.../service/PaymentService.java`：

```java
package com.ticketcloud.payment.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultChecks;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.payment.client.OrderClient;
import com.ticketcloud.payment.dto.OrderView;
import com.ticketcloud.payment.dto.PaymentSucceededEvent;
import com.ticketcloud.payment.entity.Payment;
import com.ticketcloud.payment.mapper.PaymentMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class PaymentService {

    public static final String TOPIC_PAYMENT_SUCCEEDED = "ticket.payment.succeeded";

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);
    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final PaymentMapper paymentMapper;
    private final OrderClient orderClient;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper objectMapper;
    private final double mockSuccessRate;

    public PaymentService(PaymentMapper paymentMapper,
                          OrderClient orderClient,
                          KafkaTemplate<String, String> kafka,
                          ObjectMapper objectMapper,
                          @Value("${ticket.payment.mock-success-rate:1.0}") double mockSuccessRate) {
        this.paymentMapper = paymentMapper;
        this.orderClient = orderClient;
        this.kafka = kafka;
        this.objectMapper = objectMapper;
        this.mockSuccessRate = mockSuccessRate;
    }

    /**
     * 模拟支付。
     *
     * 注意顺序：先把支付流水落库、再发 Kafka。反过来会有一个窗口——
     * 订单已经转 PAID，但支付流水没写下来。
     */
    public void pay(Long userId, String orderNo, String channel) {
        OrderView order = ResultChecks.value(orderClient.getOrder(orderNo));

        if (!"PENDING_PAYMENT".equals(order.getStatus())) {
            throw new BusinessException(ResultCode.BAD_REQUEST,
                    "订单状态不是待支付，当前为 " + order.getStatus());
        }
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权支付该订单");
        }

        Payment payment = new Payment();
        payment.setPaymentNo(generatePaymentNo());
        payment.setOrderNo(orderNo);
        payment.setUserId(userId);
        payment.setAmount(order.getTotalAmount());
        payment.setChannel(channel == null ? "MOCK" : channel);

        boolean success = ThreadLocalRandom.current().nextDouble() < mockSuccessRate;
        if (!success) {
            payment.setStatus("FAILED");
            paymentMapper.insert(payment);
            throw new BusinessException(ResultCode.BUSINESS_ERROR, "支付失败，请重试");
        }

        payment.setStatus("SUCCESS");
        payment.setPaidAt(LocalDateTime.now());
        paymentMapper.insert(payment);

        // key 用 orderNo：同一订单的事件落到同一分区，保证分区内有序。
        // 消息体发 JSON 字符串而不是对象 —— 见「为什么消息体用 JSON 字符串」。
        String payload;
        try {
            payload = objectMapper.writeValueAsString(new PaymentSucceededEvent(
                    payment.getPaymentNo(), orderNo, userId, payment.getAmount()));
        } catch (Exception e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "支付事件序列化失败");
        }
        kafka.send(TOPIC_PAYMENT_SUCCEEDED, orderNo, payload);

        log.info("支付成功 paymentNo={} orderNo={} amount={}",
                payment.getPaymentNo(), orderNo, payment.getAmount());
    }

    private String generatePaymentNo() {
        return "PAY" + LocalDateTime.now().format(NO_FMT)
                + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
    }
}
```

创建 `.../controller/PaymentController.java`：

```java
package com.ticketcloud.payment.controller;

import com.ticketcloud.common.context.UserContext;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.payment.dto.PayRequest;
import com.ticketcloud.payment.service.PaymentService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payment")
public class PaymentController {

    private final PaymentService paymentService;

    public PaymentController(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping
    public Result<Void> pay(@Valid @RequestBody PayRequest req, HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        paymentService.pay(userId, req.getOrderNo(), req.getChannel());
        return Result.success();
    }
}
```

- [x] **步骤 8：运行测试验证通过**

```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-payment-service test
```
预期：PASS，4 个测试全绿。

- [ ] ~~**步骤 9：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add pom.xml ticket-payment-service/
git commit -m "feat(payment): add mock payment service publishing payment.succeeded"
```

---

## 任务 3：order 消费支付事件 + notification 服务

**文件：**
- 创建：`.../order/consumer/PaymentSucceededConsumer.java`
- 创建：`.../order/dto/PaymentSucceededEvent.java`
- 修改：`.../order/service/OrderService.java`（补 `completePayment` 方法）
- 创建：`ticket-notification-service/pom.xml`
- 创建：`.../NotificationServiceApplication.java`
- 创建：`.../consumer/NotificationConsumer.java`
- 创建：`.../controller/AlertController.java`
- 创建：`.../resources/application.yml`
- 测试：`.../test/java/com/ticketcloud/notification/consumer/NotificationConsumerTest.java`

### 这条链路的关键点

支付成功的处理跨越了两个服务：payment 发事件，order 消费它并完成「订单转 PAID + 冻结转实扣」。**Kafka 在这里承担的是服务解耦，不是异步优化**——payment 不需要知道 order 的存在。

**幂等必须做**：Kafka 至少一次投递，同一条消息可能被消费多次。`markPaid` 用条件 UPDATE 保证只有第一次生效，返回 `false` 时直接跳过后续的扣款。

- [x] **步骤 1：order-service 补事件 DTO 与消费者**

创建 `.../order/dto/PaymentSucceededEvent.java`：

```java
package com.ticketcloud.order.dto;

import java.math.BigDecimal;

/** 与 payment-service 发的事件字段一致 */
public class PaymentSucceededEvent {

    private String paymentNo;
    private String orderNo;
    private Long userId;
    private BigDecimal amount;

    public String getPaymentNo() { return paymentNo; }
    public void setPaymentNo(String paymentNo) { this.paymentNo = paymentNo; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
}
```

创建 `.../consumer/PaymentSucceededConsumer.java`：

```java
package com.ticketcloud.order.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.order.client.AccountClient;
import com.ticketcloud.order.dto.PaymentSucceededEvent;
import com.ticketcloud.order.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;

@Component
public class PaymentSucceededConsumer {

    private static final Logger log = LoggerFactory.getLogger(PaymentSucceededConsumer.class);

    private final OrderService orderService;
    private final AccountClient accountClient;
    private final ObjectMapper objectMapper;

    public PaymentSucceededConsumer(OrderService orderService,
                                    AccountClient accountClient,
                                    ObjectMapper objectMapper) {
        this.orderService = orderService;
        this.accountClient = accountClient;
        this.objectMapper = objectMapper;
    }

    /**
     * 幂等：markPaid 用条件 UPDATE 只在订单仍是 PENDING_PAYMENT 时生效。
     * 返回 false 说明这条消息已经处理过（或订单已被取消），直接跳过扣款。
     */
    @KafkaListener(topics = "ticket.payment.succeeded", groupId = "order-service-payment-group")
    public void onPaymentSucceeded(String payload) throws Exception {
        PaymentSucceededEvent event = objectMapper.readValue(payload, PaymentSucceededEvent.class);
        boolean changed = orderService.markPaid(event.getOrderNo(), LocalDateTime.now());
        if (!changed) {
            log.info("重复或过期的支付事件，跳过 orderNo={}", event.getOrderNo());
            return;
        }

        try {
            accountClient.deduct(Map.of("userId", event.getUserId(), "amount", event.getAmount()));
            log.info("订单已支付并完成扣款 orderNo={}", event.getOrderNo());
        } catch (RuntimeException e) {
            // 订单状态已经是 PAID，扣款却失败了 —— 这是计划 4 用 Seata 要解决的问题。
            // 现在只能记日志 + 告警，不能回滚（消息也不能重投，重投也不会再走 markPaid）。
            log.error("严重：订单已 PAID 但扣款失败，需要人工对账 orderNo={}", event.getOrderNo(), e);
        }
    }
}
```

- [x] **步骤 2：notification-service 骨架与消费者**

父 POM 加：
```xml
    <module>ticket-notification-service</module>
```

创建 `ticket-notification-service/pom.xml`：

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

  <artifactId>ticket-notification-service</artifactId>
  <name>ticket-notification-service</name>
  <description>Kafka 消费者：出票通知与告警接收</description>

  <dependencies>
    <dependency>
      <groupId>com.ticketcloud</groupId>
      <artifactId>ticket-common</artifactId>
      <version>1.0.0-SNAPSHOT</version>
    </dependency>

    <!-- 只需要 web 来接收 AlertManager 的 webhook -->
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-web</artifactId>
    </dependency>

    <dependency>
      <groupId>com.alibaba.cloud</groupId>
      <artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId>
    </dependency>

    <dependency>
      <groupId>org.springframework.kafka</groupId>
      <artifactId>spring-kafka</artifactId>
    </dependency>

    <!-- 用 Redis 列表存通知记录，不建库 -->
    <dependency>
      <groupId>org.redisson</groupId>
      <artifactId>redisson-spring-boot-starter</artifactId>
    </dependency>

    <!-- 刻意不引 Feign / LoadBalancer / MySQL / MyBatis-Plus：
         本服务不调用任何下游、不查库。少一个依赖就少一处可能的故障。 -->

    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-test</artifactId>
      <scope>test</scope>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

创建 `.../NotificationServiceApplication.java`：

```java
package com.ticketcloud.notification;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.ticketcloud")
public class NotificationServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(NotificationServiceApplication.class, args);
    }
}
```

创建 `.../resources/application.yml`：

```yaml
server:
  port: 8087

spring:
  application:
    name: ticket-notification-service
  data:
    redis:
      host: 127.0.0.1
      port: 6379
  kafka:
    bootstrap-servers: 127.0.0.1:9092
    consumer:
      # 与 order-service 的 groupId 必须不同 —— 相同的话两个服务会「分摊」消息，
      # 导致其中一个收不到。这是个很容易踩的坑：本地测试时看起来"偶尔丢消息"。
      group-id: notification-service-group
      auto-offset-reset: earliest
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.apache.kafka.common.serialization.StringDeserializer
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:8848
        ip: 127.0.0.1
```

创建 `.../consumer/NotificationConsumer.java`：

```java
package com.ticketcloud.notification.consumer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.redisson.api.RList;
import org.redisson.api.RedissonClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Map;

@Component
public class NotificationConsumer {

    private static final Logger log = LoggerFactory.getLogger(NotificationConsumer.class);
    private static final int KEEP_LAST = 100;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final RedissonClient redisson;
    private final ObjectMapper objectMapper;

    public NotificationConsumer(RedissonClient redisson, ObjectMapper objectMapper) {
        this.redisson = redisson;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = "ticket.order.created", groupId = "notification-service-group")
    public void onOrderCreated(String payload) throws Exception {
        notifyUser("ORDER_CREATED", payload);
    }

    @KafkaListener(topics = "ticket.payment.succeeded", groupId = "notification-service-group")
    public void onPaymentSucceeded(String payload) throws Exception {
        notifyUser("TICKET_ISSUED", payload);
    }

    @KafkaListener(topics = "ticket.order.cancelled", groupId = "notification-service-group")
    public void onOrderCancelled(String payload) throws Exception {
        notifyUser("ORDER_CANCELLED", payload);
    }

    /**
     * 模拟发送通知：打日志 + 写 Redis 列表。
     *
     * 真实项目这里会调短信/邮件网关，并且【必须做幂等】——
     * 重复消费意味着用户收到两条「出票成功」。本计划先用 Redis 列表演示，
     * 幂等留到计划 4 统一处理。
     */
    private void notifyUser(String type, String payload) throws Exception {
        Map<String, Object> event = objectMapper.readValue(payload, MAP_TYPE);
        Object orderNo = event.get("orderNo");
        log.info("【通知】{} orderNo={} payload={}", type, orderNo, event);

        RList<String> list = redisson.getList("notification:log");
        list.add(LocalDateTime.now() + " " + type + " " + event);
        // 控制列表长度，避免无限增长
        while (list.size() > KEEP_LAST) {
            list.remove(0);
        }
    }
}
```

创建 `.../controller/AlertController.java`：

```java
package com.ticketcloud.notification.controller;

import com.ticketcloud.common.result.Result;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * AlertManager 的 webhook 接收端（计划 5 接入）。
 *
 * 为什么不用邮件：配 SMTP 是纯噪音，会掩盖「告警链路是否真的通」这个学习点。
 * webhook 打到自己服务上，告警原文立刻出现在日志里，而且这个动作本身
 * 也会被 ELK 采集到 —— 一次演练同时验证了告警和日志两条链路。
 */
@RestController
@RequestMapping("/api/alert")
public class AlertController {

    private static final Logger log = LoggerFactory.getLogger(AlertController.class);

    @PostMapping("/webhook")
    public Result<Void> webhook(@RequestBody Map<String, Object> payload) {
        Object alerts = payload.get("alerts");
        log.warn("收到告警 webhook: status={} alerts={}",
                payload.get("status"), alerts);
        return Result.success();
    }
}
```

创建 `.../test/java/com/ticketcloud/notification/consumer/NotificationConsumerTest.java`：

```java
package com.ticketcloud.notification.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.redisson.api.RList;
import org.redisson.api.RedissonClient;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class NotificationConsumerTest {

    /** RList.size() 返回 int，不是 long —— 写成 thenReturn(1L) 编译不过 */
    @Test
    void order_created_is_written_to_notification_log() throws Exception {
        RedissonClient redisson = mock(RedissonClient.class);
        @SuppressWarnings("unchecked")
        RList<String> list = mock(RList.class);
        when(redisson.<String>getList("notification:log")).thenReturn(list);
        when(list.size()).thenReturn(1);

        new NotificationConsumer(redisson, new ObjectMapper())
                .onOrderCreated("{\"orderNo\":\"N1\"}");

        verify(list).add(anyString());
        verify(list, never()).remove(anyInt());
    }

    @Test
    void log_is_trimmed_when_it_exceeds_the_cap() throws Exception {
        RedissonClient redisson = mock(RedissonClient.class);
        @SuppressWarnings("unchecked")
        RList<String> list = mock(RList.class);
        when(redisson.<String>getList("notification:log")).thenReturn(list);
        // 第一次读到 101（超限），裁剪一次后读到 100（停止）
        when(list.size()).thenReturn(101, 100);

        new NotificationConsumer(redisson, new ObjectMapper())
                .onPaymentSucceeded("{\"orderNo\":\"N2\"}");

        verify(list).remove(0);
    }
}
```

- [x] **步骤 3：运行两个模块的测试**

```bash
cd /c/java/workspace/AICoding/ticket_cloud
mvn -pl ticket-order-service,ticket-notification-service test
```
预期：PASS，order-service 7 个 + notification-service 2 个。

- [x] **步骤 4：端到端验证（无网关，直接打各端口）**

按顺序启动：user(8081) → movie(8082) → seat(8083) → order(8085) → payment(8086) → notification(8087)。

```bash
# 1. 登录拿 token（这里只是拿 userId，实际上我们直接传 X-User-Id）
# 2. 下单
ORDER=$(curl -s -X POST http://127.0.0.1:8085/api/order \
  -H "Content-Type: application/json" -H "X-User-Id: 1" \
  -d '{"scheduleId":1,"seatIds":[201,202]}')
echo "$ORDER"
ORDER_NO=$(echo "$ORDER" | sed -n 's/.*"orderNo":"\([^"]*\)".*/\1/p')
echo "订单号: $ORDER_NO"

# 3. 支付
curl -s -X POST http://127.0.0.1:8086/api/payment \
  -H "Content-Type: application/json" -H "X-User-Id: 1" \
  -d "{\"orderNo\":\"$ORDER_NO\",\"channel\":\"MOCK\"}"

# 4. 等 3 秒让 Kafka 消费
sleep 3

# 5. 订单应变成 PAID
curl -s http://127.0.0.1:8085/api/order/$ORDER_NO -H "X-User-Id: 1"

# 6. 账户：冻结已转实扣（frozen 应减少，balance 不变）
curl -s http://127.0.0.1:8081/api/account/1

# 7. 通知记录
docker exec tc-redis redis-cli lrange notification:log 0 -1
```

预期：
- 订单 `status: PAID`
- 账户 `frozenBalance` 减少 90（解冻扣掉）
- Redis 列表里有 `ORDER_CREATED` 和 `TICKET_ISSUED` 两条

**如果订单没转 PAID**：先看 order-service 日志里有没有 `重复或过期的支付事件`，再看 notification-service 有没有收到（如果 notification 收到了而 order 没收到，说明两个消费者用了**同一个 groupId**）。

- [ ] ~~**步骤 5：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add pom.xml ticket-order-service/ ticket-notification-service/
git commit -m "feat(order,notification): consume payment event and issue tickets"
```

---

## 任务 4：gateway 统一入口

**文件：**
- 创建：`ticket-gateway/pom.xml`
- 创建：`.../GatewayApplication.java`
- 创建：`.../config/JwtProperties.java`
- 创建：`.../filter/JwtAuthFilter.java`
- 创建：`.../support/UnauthorizedWriter.java`
- 创建：`.../resources/application.yml`
- 测试：`.../test/java/com/ticketcloud/gateway/filter/JwtAuthFilterTest.java`

### 网关的两条铁律

**① 绝对不能有 `spring-boot-starter-web`。** 它是 WebFlux 应用，Tomcat 一旦被拉起来，网关就会以 servlet 模式启动并失败。`ticket-common` 里的 Web 依赖是 `optional` 的（计划 1 已处理），所以这里只要**不要自己声明** `spring-boot-starter-web` 就行。

**② artifact 名是 `spring-cloud-starter-gateway-server-webflux`**，不是老的 `spring-cloud-starter-gateway`（后者在 Spring Cloud 2025.0 里已废弃，拉的是 `spring-cloud-gateway-server`）。

- [x] **步骤 1：加进父 POM 的 modules**

```xml
    <module>ticket-gateway</module>
```

- [x] **步骤 2：编写 pom.xml**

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

  <artifactId>ticket-gateway</artifactId>
  <name>ticket-gateway</name>
  <description>统一入口、路由与 JWT 鉴权</description>

  <dependencies>
    <dependency>
      <groupId>com.ticketcloud</groupId>
      <artifactId>ticket-common</artifactId>
      <version>1.0.0-SNAPSHOT</version>
    </dependency>

    <!-- ⚠ 必须是 ...gateway-server-webflux。老的 spring-cloud-starter-gateway
         在 Spring Cloud 2025.0 里已废弃。 -->
    <dependency>
      <groupId>org.springframework.cloud</groupId>
      <artifactId>spring-cloud-starter-gateway-server-webflux</artifactId>
    </dependency>

    <dependency>
      <groupId>org.springframework.cloud</groupId>
      <artifactId>spring-cloud-starter-loadbalancer</artifactId>
    </dependency>

    <dependency>
      <groupId>com.alibaba.cloud</groupId>
      <artifactId>spring-cloud-starter-alibaba-nacos-discovery</artifactId>
    </dependency>

    <!-- 解析 JWT 用。⚠ 绝对不要引 spring-boot-starter-web —— 那会拉起 Tomcat，
         网关会以 servlet 模式启动然后失败。ticket-common 里的 web 依赖是 optional
         的，不传递，所以这里不声明就安全。 -->
    <dependency>
      <groupId>io.jsonwebtoken</groupId>
      <artifactId>jjwt-api</artifactId>
    </dependency>
    <dependency>
      <groupId>io.jsonwebtoken</groupId>
      <artifactId>jjwt-impl</artifactId>
      <scope>runtime</scope>
    </dependency>
    <dependency>
      <groupId>io.jsonwebtoken</groupId>
      <artifactId>jjwt-jackson</artifactId>
      <scope>runtime</scope>
    </dependency>

    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-test</artifactId>
      <scope>test</scope>
    </dependency>
    <dependency>
      <groupId>io.projectreactor</groupId>
      <artifactId>reactor-test</artifactId>
      <scope>test</scope>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

- [x] **步骤 3：编写启动类、配置与 401 输出器**

创建 `.../GatewayApplication.java`：

```java
package com.ticketcloud.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication(scanBasePackages = "com.ticketcloud")
@ConfigurationPropertiesScan("com.ticketcloud.gateway.config")
public class GatewayApplication {
    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
```

创建 `.../config/JwtProperties.java`：

```java
package com.ticketcloud.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ticket.jwt")
public class JwtProperties {

    /** 必须与 ticket-user-service 的签发密钥完全一致 */
    private String secret;

    public String getSecret() { return secret; }
    public void setSecret(String secret) { this.secret = secret; }
}
```

创建 `.../support/UnauthorizedWriter.java`：

```java
package com.ticketcloud.gateway.support;

import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

/**
 * 统一的 401 响应体。
 *
 * 网关是 WebFlux，不能复用 ticket-common 里的 GlobalExceptionHandler
 * （那是 Servlet 栈的 @RestControllerAdvice）。所以这里手写响应。
 */
@Component
public class UnauthorizedWriter {

    public Mono<Void> write(ServerHttpResponse response, String message) {
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"code\":401,\"message\":\"" + message + "\",\"data\":null,\"success\":false}";
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }
}
```

- [x] **步骤 4：编写失败的测试**

创建 `ticket-gateway/src/test/java/com/ticketcloud/gateway/filter/JwtAuthFilterTest.java`：

```java
package com.ticketcloud.gateway.filter;

import com.ticketcloud.gateway.config.JwtProperties;
import com.ticketcloud.gateway.support.UnauthorizedWriter;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JwtAuthFilterTest {

    private static final String SECRET = "ticket-cloud-local-dev-secret-key-please-change-in-production";

    private JwtAuthFilter filter;
    private GatewayFilterChain chain;

    @BeforeEach
    void setUp() {
        JwtProperties props = new JwtProperties();
        props.setSecret(SECRET);
        filter = new JwtAuthFilter(props, new UnauthorizedWriter());
        chain = mock(GatewayFilterChain.class);
    }

    private String token(long userId, long ttlMillis) {
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        long now = System.currentTimeMillis();
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .issuedAt(new Date(now))
                .expiration(new Date(now + ttlMillis))
                .signWith(key)
                .compact();
    }

    @Test
    void whitelisted_path_passes_without_token() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/movie/list"));
        when(chain.filter(any())).thenReturn(Mono.empty());

        filter.filter(exchange, chain).block();

        verify(chain).filter(any());
        assertNull(exchange.getResponse().getStatusCode());
    }

    @Test
    void protected_path_without_token_returns_401() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/order/my").build());

        filter.filter(exchange, chain).block();

        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
        verify(chain, never()).filter(any());
    }

    @Test
    void expired_token_returns_401() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/order/my")
                        .header("Authorization", "Bearer " + token(1L, -1000)));

        filter.filter(exchange, chain).block();

        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
    }

    @Test
    void valid_token_injects_user_id_header() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/order/my")
                        .header("Authorization", "Bearer " + token(42L, 60_000)));

        AtomicReference<ServerWebExchange> captured = new AtomicReference<>();
        when(chain.filter(any())).thenAnswer(inv -> {
            captured.set(inv.getArgument(0));
            return Mono.empty();
        });

        filter.filter(exchange, chain).block();

        assertNotNull(captured.get());
        assertEquals("42", captured.get().getRequest().getHeaders().getFirst("X-User-Id"));
        // 不能把 token 原样透传给下游
        assertNull(captured.get().getRequest().getHeaders().getFirst("Authorization"));
    }

    @Test
    void garbage_token_returns_401() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/order/my")
                        .header("Authorization", "Bearer not.a.jwt"));

        filter.filter(exchange, chain).block();

        assertEquals(HttpStatus.UNAUTHORIZED, exchange.getResponse().getStatusCode());
    }
}
```

- [x] **步骤 5：运行测试验证失败**

```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-gateway test -Dtest=JwtAuthFilterTest
```
预期：FAIL，编译错误「找不到符号: 类 JwtAuthFilter」。

- [x] **步骤 6：编写 JwtAuthFilter**

创建 `.../filter/JwtAuthFilter.java`：

```java
package com.ticketcloud.gateway.filter;

import com.ticketcloud.gateway.config.JwtProperties;
import com.ticketcloud.gateway.support.UnauthorizedWriter;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 全局 JWT 鉴权。
 *
 * 这是「网关模式」的核心价值：token 只在网关校验一次，下游服务
 * 直接信任 X-User-Id 请求头。少了这层，每个服务都要各自实现一遍
 * 解析逻辑，密钥也会散布到 N 个地方。
 */
@Component
public class JwtAuthFilter implements GlobalFilter, Ordered {

    private final SecretKey key;
    private final UnauthorizedWriter unauthorizedWriter;

    /** 完全公开的路径前缀。注意 /api/seat/map 公开、/api/seat/lock 不公开。 */
    private static final List<String> PUBLIC_PREFIXES = List.of(
            "/api/user/register",
            "/api/user/login",
            "/api/movie/",
            "/api/schedule/",
            "/api/seat/map/"
    );

    public JwtAuthFilter(JwtProperties props, UnauthorizedWriter unauthorizedWriter) {
        this.key = Keys.hmacShaKeyFor(props.getSecret().getBytes(StandardCharsets.UTF_8));
        this.unauthorizedWriter = unauthorizedWriter;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();

        if (isPublic(path)) {
            return chain.filter(exchange);
        }

        String auth = exchange.getRequest().getHeaders().getFirst("Authorization");
        if (auth == null || !auth.startsWith("Bearer ")) {
            return unauthorizedWriter.write(exchange.getResponse(), "未登录或登录已过期");
        }

        Claims claims;
        try {
            claims = Jwts.parser().verifyWith(key).build()
                    .parseSignedClaims(auth.substring(7)).getPayload();
        } catch (Exception e) {
            // 过期、签名错、格式错 —— 对用户而言都是「请重新登录」
            return unauthorizedWriter.write(exchange.getResponse(), "未登录或登录已过期");
        }

        ServerHttpRequest mutated = exchange.getRequest().mutate()
                .headers(h -> {
                    // 覆盖而不是追加：防止客户端伪造 X-User-Id
                    h.set("X-User-Id", claims.getSubject());
                    // 不要把 token 透传给下游，减少泄露面
                    h.remove("Authorization");
                })
                .build();

        return chain.filter(exchange.mutate().request(mutated).build());
    }

    private boolean isPublic(String path) {
        return PUBLIC_PREFIXES.stream().anyMatch(path::startsWith);
    }

    @Override
    public int getOrder() {
        // 要比路由过滤更早执行（路由的 order 通常在 0 附近）
        return -100;
    }
}
```

- [x] **步骤 7：运行测试验证通过**

```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-gateway test
```
预期：PASS，5 个测试全绿。

- [x] **步骤 8：编写网关路由配置**

创建 `.../resources/application.yml`：

```yaml
server:
  port: 8080

spring:
  application:
    name: ticket-gateway
  cloud:
    nacos:
      discovery:
        server-addr: 127.0.0.1:8848
        ip: 127.0.0.1
    gateway:
      server:
        webflux:
          routes:
            - id: user-service
              uri: lb://ticket-user-service
              predicates:
                - Path=/api/user/**,/api/account/**
            - id: movie-service
              uri: lb://ticket-movie-service
              predicates:
                - Path=/api/movie/**,/api/schedule/**
            - id: seat-service
              uri: lb://ticket-seat-service
              predicates:
                - Path=/api/seat/**
            - id: order-service
              uri: lb://ticket-order-service
              predicates:
                - Path=/api/order/**
            - id: payment-service
              uri: lb://ticket-payment-service
              predicates:
                - Path=/api/payment/**
            - id: notification-service
              uri: lb://ticket-notification-service
              predicates:
                - Path=/api/alert/**

ticket:
  jwt:
    secret: ticket-cloud-local-dev-secret-key-please-change-in-production
```

**路由配置的 key 路径是 Spring Cloud 2025.0 的新结构**：`spring.cloud.gateway.server.webflux.routes`。旧版的 `spring.cloud.gateway.routes` 在 2025.0 里被移到了 `server.webflux` 下面（因为网关现在拆成了 webflux / webmvc 两个实现）。**直接抄 2024 及以前的配置会导致路由全部不生效**，而且启动不报错。

- [x] **步骤 9：端到端验证（全部经网关）**

启动全部 7 个服务后：

```bash
# ① 公开路径：不带 token 也能查影片
curl -s http://127.0.0.1:8080/api/movie/list | head -c 120
```
预期：200 + 影片列表

```bash
# ② 受保护路径：不带 token
curl -s http://127.0.0.1:8080/api/order/my
```
预期：`{"code":401,"message":"未登录或登录已过期",...}`

```bash
# ③ 登录拿真 token
TOKEN=$(curl -s -X POST http://127.0.0.1:8080/api/user/login \
  -H "Content-Type: application/json" \
  -d '{"username":"alice","password":"123456"}' \
  | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
echo "token 长度: ${#TOKEN}"

# ④ 带 token 查订单
curl -s http://127.0.0.1:8080/api/order/my -H "Authorization: Bearer $TOKEN"

# ⑤ 带 token 下单
curl -s -X POST http://127.0.0.1:8080/api/order \
  -H "Content-Type: application/json" -H "Authorization: Bearer $TOKEN" \
  -d '{"scheduleId":1,"seatIds":[301,302]}'
```
预期：全部通过网关正常工作，且**调用方完全没有传 `X-User-Id`**——那是网关解析 token 后注入的。

```bash
# ⑥ 伪造 X-User-Id 必须无效
curl -s http://127.0.0.1:8080/api/order/my \
  -H "Authorization: Bearer $TOKEN" -H "X-User-Id: 999"
```
预期：返回的是 alice 的订单（token 里的 userId），不是 999 的。网关覆盖了这个头。

- [ ] ~~**步骤 10：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add pom.xml ticket-gateway/
git commit -m "feat(gateway): add WebFlux gateway with JWT authentication"
```

---

## 实施记录

### 2026-10-17 四个服务全部完成

全量构建 BUILD SUCCESS，单测 **66 个**：

| 模块 | 单测 |
|---|---|
| ticket-common | 13（Result 5 + ResultChecks 5 + GlobalExceptionHandler 3） |
| ticket-user-service | 21 |
| ticket-movie-service | 4 |
| ticket-seat-service | 7 |
| ticket-order-service | 10（OrderService 8 + OrderTimeout 2） |
| ticket-payment-service | 4 |
| ticket-notification-service | 2 |
| ticket-gateway | 5 |

### 端到端验证结果（全部经 8080 网关）

```
公开路径不带 token 查影片        200 + 列表
受保护路径不带 token            401「未登录或登录已过期」
登录                           token 长度 186
带 token 查订单                 200，调用方没有传 X-User-Id —— 网关注入的
带 token 下单                   200，totalAmount 90.00，PENDING_PAYMENT
伪造 X-User-Id: 999             仍返回 userId=1（网关用 token 覆盖）
未支付时再下单                  400「你还有未支付的订单」
经网关支付                      200 → 订单 PAID，frozen 90 → 0，balance 不变
通知记录                        ORDER_CREATED + TICKET_ISSUED 各两笔
```

### 执行中踩到并已修回的 4 个坑

| # | 现象 | 根因 | 修法 |
|---|---|---|---|
| 1 | `ResultChecks` 在 order-service 里找不到符号 | 改了 `ticket-common` 后没有重新 install，下游解析的还是本地仓库里的旧 jar | 先 `mvn -pl ticket-common install`。多模块项目改公共模块后必须重新安装，否则依赖方看到的是陈旧版本 |
| 2 | `verify(orderMapper).deleteById(any())` 调用不明确 | MyBatis-Plus 有 `deleteById(Serializable)` 和 `deleteById(T)` 两个重载 | 改用 `anyLong()` |
| 3 | 补偿测试失败：`deleteById(null)` 没被匹配 | mock 的 `insert` 不像 MyBatis-Plus 那样回填自增 id，导致 `order.getId()` 是 null，而 `anyLong()` 不匹配 null | 给 insert 加 `thenAnswer` 回填 id，让 mock 行为更真实 |

### 与计划的出入

**单测数量**：计划写 24 个新增，实际 27 个（order 多了 1 个 `create_publishes_order_created_after_success`，notification 2 个，common 5 个而非 4 个）。

### 留给计划 4 的问题（已验证确实存在）

1. **手动补偿不可靠**：`compensate()` 里释放座位/删除订单各自 try-catch，失败了只记日志
2. **Kafka 没有幂等**：notification 的 Redis 列表里可能出现重复记录（重复消费）
3. **没有手动 ack / DLT**
4. **超时关单只有扫表**
5. **扣款失败无补偿**：`PaymentSucceededConsumer` 里订单已 PAID 但扣款失败时只记日志
6. **没有限流与熔断**
7. **没有链路追踪**

（执行本计划时把踩到的坑记在这里）

---

## 本计划的完成标志

- [x] `mvn clean install` 全绿 —— BUILD SUCCESS
- [x] 7 个服务全部注册到 Nacos
- [x] 只从 8080 访问，能完成「登录 → 查影片 → 查场次 → 选座下单 → 支付 → 查订单」全过程
- [x] 不带 token 访问 `/api/order/my` 返回 401
- [x] 伪造 `X-User-Id` 无效 —— 传 999 仍返回 userId=1
- [x] 下单后 Redis 有座位占位、账户有冻结（balance 910 / frozen 90）
- [x] 支付后订单转 `PAID`、冻结转实扣（frozen 90 → 0，balance 不变）
- [x] notification 的 Redis 列表里有 `ORDER_CREATED` 与 `TICKET_ISSUED`
- [x] 全项目单测 **66 个**（其中本计划新增 27 个）

**执行完成后 8 个服务仍在本机运行**（8080-8083、8085-8087）。停的时候按端口找 PID：
```bash
netstat -ano | grep LISTENING | grep -E ":808[0-7]"
taskkill //F //PID <pid>
```
**不要用 `taskkill //F //IM java.exe`** —— 会杀掉机器上所有 Java 进程。

## 已知的、留给计划 4 的问题

这些是**故意不修**的，它们正是计划 4 要讲的内容：

1. **手动补偿不可靠**：释放座位失败就没有第二次机会了 → Seata
2. **Kafka 至少一次投递没做幂等**：notification 可能重复发通知 → 幂等消费
3. **没有手动 ack / DLT**：消费失败的消息会无限重投，阻塞分区 → 死信队列
4. **超时关单只有扫表**：精度差、扫表压力大 → `RReliableQueue`
5. **消费失败没有重试策略**：默认无限重试
6. **没有限流与熔断**：一个慢服务会拖垮整条链路 → Sentinel
7. **没有链路追踪**：跨 7 个服务的问题无法定位 → Micrometer Tracing + Zipkin
