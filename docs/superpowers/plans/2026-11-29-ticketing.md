# 出票能力实现计划

> **面向 AI 代理的工作者：** 必需子技能：使用 superpowers:subagent-driven-development（推荐）或 superpowers:executing-plans 逐任务实现此计划。步骤使用复选框（`- [ ]`）语法来跟踪进度。
>
> **提交约定：** 遵循用户全局 CLAUDE.md，本计划不包含自动 `git commit` 步骤。每个任务结束时展示变更摘要，由用户决定提交时机。

**目标：** 支付成功后在同一本地事务内完成出票并推进订单到 `COMPLETED`，提供票据查询接口，通知改为在真实出票后发送。

**架构：** `ticket_order` 库新增 `ticket` 表（一座一票）。`TicketIssuer` 以独立 `@Component` 承载 `@Transactional`，条件更新 `PENDING_PAYMENT → COMPLETED` 并批量插票；`OrderService` 在事务提交后发布 `ticket.tickets.issued`；`notification-service` 改订阅该事件。

**技术栈：** Spring Boot 3 / MyBatis-Plus / Kafka / Vue 3 + TypeScript + Element Plus + qrcode

**规格：** `docs/superpowers/specs/2026-11-29-ticketing-design.md`

---

## 文件结构

**后端（order-service）**
- 创建 `ticket-order-service/src/main/java/com/ticketcloud/order/entity/TicketEntity.java` — 票据实体
- 创建 `ticket-order-service/src/main/java/com/ticketcloud/order/mapper/TicketMapper.java` — 票据查询/写入
- 修改 `ticket-order-service/src/main/java/com/ticketcloud/order/mapper/OrderMapper.java` — 完成订单、按订单号查询
- 修改 `ticket-order-service/src/main/java/com/ticketcloud/order/mapper/OrderItemMapper.java` — 按订单号查明细
- 创建 `ticket-order-service/src/main/java/com/ticketcloud/order/service/TicketIssuer.java` — 同事务出票
- 创建 `ticket-order-service/src/main/java/com/ticketcloud/order/service/TicketService.java` — 票据查询
- 创建 `ticket-order-service/src/main/java/com/ticketcloud/order/controller/TicketController.java` — 票据 API
- 创建 `ticket-order-service/src/main/java/com/ticketcloud/order/dto/TicketResponse.java` — 票据响应
- 创建 `ticket-order-service/src/main/java/com/ticketcloud/order/config/KafkaTopicConfig.java` — `ticket.tickets.issued` 与 DLT
- 修改 `ticket-order-service/src/main/java/com/ticketcloud/order/service/OrderService.java` — 接线、事件、删除 `markPaid`
- 修改 `ticket-order-service/src/main/java/com/ticketcloud/order/consumer/PaymentSucceededConsumer.java` — 改调 `completeAndIssue`
- 修改 `docker/init-sql/05-ticket-order.sql` — 建表

**后端（notification-service）**
- 修改 `ticket-notification-service/src/main/java/com/ticketcloud/notification/consumer/NotificationConsumer.java` — 改订阅出票事件
- 修改 `ticket-notification-service/src/test/java/com/ticketcloud/notification/consumer/NotificationConsumerTest.java`

**测试**
- 创建 `ticket-order-service/src/test/java/com/ticketcloud/order/service/TicketIssuerTest.java`
- 创建 `ticket-order-service/src/test/java/com/ticketcloud/order/service/TicketServiceTest.java`
- 修改 `ticket-order-service/src/test/java/com/ticketcloud/order/service/OrderServiceTest.java`
- 修改 `ticket-order-service/src/test/java/com/ticketcloud/order/consumer/PaymentSucceededConsumerTest.java`

**前端**
- 修改 `frontend/src/types/api.ts` — `TicketStatus` / `TicketResponse`
- 修改 `frontend/src/types/view.ts` — `TicketView`
- 创建 `frontend/src/api/tickets.ts`
- 创建 `frontend/src/composables/useTicketView.ts`
- 创建 `frontend/src/components/ticket/TicketCard.vue`
- 创建 `frontend/src/views/ticket/TicketListView.vue`
- 修改 `frontend/src/router/index.ts`
- 修改 `frontend/src/components/common/AppHeader.vue`
- 修改 `frontend/src/views/order/OrderDetailView.vue`
- 修改 `frontend/src/utils/status.ts`
- 修改 `frontend/src/components/order/OrderStatusSteps.vue`
- 修改 `frontend/src/views/order/OrderListView.vue`

**文档**
- 修改 `docs/superpowers/specs/2026-10-14-ticket-cloud-design.md`

---

### 任务 1：票据数据模型

**文件：**
- 创建：`ticket-order-service/src/main/java/com/ticketcloud/order/entity/TicketEntity.java`
- 创建：`ticket-order-service/src/main/java/com/ticketcloud/order/mapper/TicketMapper.java`
- 修改：`docker/init-sql/05-ticket-order.sql`

- [ ] **步骤 1：新增建表 SQL**

在 `docker/init-sql/05-ticket-order.sql` 的 `order_item` 建表之后追加：

```sql
CREATE TABLE IF NOT EXISTS ticket (
  id          BIGINT PRIMARY KEY AUTO_INCREMENT,
  ticket_no   VARCHAR(32)  NOT NULL COMMENT '票号，随机生成，全局唯一',
  order_no    VARCHAR(32)  NOT NULL,
  user_id     BIGINT       NOT NULL,
  schedule_id BIGINT       NOT NULL,
  seat_id     BIGINT       NOT NULL,
  price       DECIMAL(10,2) NOT NULL,
  status      VARCHAR(16)  NOT NULL DEFAULT 'VALID' COMMENT 'VALID/USED/REFUNDED',
  issued_at   DATETIME     NOT NULL,
  UNIQUE KEY uk_ticket_no (ticket_no),
  UNIQUE KEY uk_order_seat (order_no, seat_id),
  KEY idx_user (user_id),
  KEY idx_order (order_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='电子票';
```

- [ ] **步骤 2：创建 `TicketEntity`**

```java
package com.ticketcloud.order.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("ticket")
public class TicketEntity {

    /** 主键，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 票号，全局唯一 */
    private String ticketNo;
    /** 所属订单号 */
    private String orderNo;
    /** 持票用户，冗余便于「我的票据」查询 */
    private Long userId;
    /** 场次 ID */
    private Long scheduleId;
    /** 座位 ID */
    private Long seatId;
    /** 成交价（元） */
    private BigDecimal price;
    /** VALID / USED / REFUNDED */
    private String status;
    /** 出票时间 */
    private LocalDateTime issuedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getTicketNo() { return ticketNo; }
    public void setTicketNo(String ticketNo) { this.ticketNo = ticketNo; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public Long getSeatId() { return seatId; }
    public void setSeatId(Long seatId) { this.seatId = seatId; }
    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getIssuedAt() { return issuedAt; }
    public void setIssuedAt(LocalDateTime issuedAt) { this.issuedAt = issuedAt; }
}
```

- [ ] **步骤 3：创建 `TicketMapper`**

```java
package com.ticketcloud.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.order.entity.TicketEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 用自定义 SQL 而不是 lambdaQuery：与 OrderMapper 的 markCancelled 同理，
 * 纯 Mockito 单测没有 MyBatis 上下文，lambda 列名解析会抛异常。
 */
@Mapper
public interface TicketMapper extends BaseMapper<TicketEntity> {

    @Select("SELECT * FROM ticket WHERE user_id = #{userId} ORDER BY issued_at DESC")
    List<TicketEntity> findByUserId(@Param("userId") Long userId);

    @Select("SELECT * FROM ticket WHERE order_no = #{orderNo} ORDER BY issued_at DESC")
    List<TicketEntity> findByOrderNo(@Param("orderNo") String orderNo);
}
```

- [ ] **步骤 4：编译验证**

运行：`mvn -pl ticket-order-service -am -q -DskipTests compile`
预期：BUILD SUCCESS

- [ ] **步骤 5：展示变更摘要**

把新增文件和 SQL 片段列给用户，等待用户决定提交。

---

### 任务 2：同事务出票 `TicketIssuer`

**文件：**
- 修改：`ticket-order-service/src/main/java/com/ticketcloud/order/mapper/OrderMapper.java`
- 修改：`ticket-order-service/src/main/java/com/ticketcloud/order/mapper/OrderItemMapper.java`
- 创建：`ticket-order-service/src/main/java/com/ticketcloud/order/service/TicketIssuer.java`
- 测试：`ticket-order-service/src/test/java/com/ticketcloud/order/service/TicketIssuerTest.java`

- [ ] **步骤 1：编写失败的测试**

创建 `TicketIssuerTest`：

```java
package com.ticketcloud.order.service;

import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.entity.OrderItem;
import com.ticketcloud.order.entity.TicketEntity;
import com.ticketcloud.order.mapper.OrderItemMapper;
import com.ticketcloud.order.mapper.OrderMapper;
import com.ticketcloud.order.mapper.TicketMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class TicketIssuerTest {

    private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 11, 29, 20, 0);

    private OrderMapper orderMapper;
    private OrderItemMapper orderItemMapper;
    private TicketMapper ticketMapper;
    private TicketIssuer issuer;

    @BeforeEach
    void setUp() {
        orderMapper = mock(OrderMapper.class);
        orderItemMapper = mock(OrderItemMapper.class);
        ticketMapper = mock(TicketMapper.class);
        issuer = new TicketIssuer(orderMapper, orderItemMapper, ticketMapper);
    }

    @Test
    void issues_one_ticket_per_order_item() {
        when(orderMapper.complete(eq("O-1"), any(LocalDateTime.class))).thenReturn(1);
        when(orderMapper.findByOrderNo("O-1")).thenReturn(order());
        when(orderItemMapper.findByOrderNo("O-1"))
                .thenReturn(List.of(item(11L, "45.00"), item(12L, "45.00")));

        List<TicketEntity> tickets = issuer.completeAndIssue("O-1", PAID_AT);

        assertEquals(2, tickets.size());
        ArgumentCaptor<TicketEntity> captor = ArgumentCaptor.forClass(TicketEntity.class);
        verify(ticketMapper, times(2)).insert(captor.capture());

        Set<Long> seatIds = captor.getAllValues().stream()
                .map(TicketEntity::getSeatId)
                .collect(Collectors.toSet());
        assertEquals(Set.of(11L, 12L), seatIds);
        assertTrue(captor.getAllValues().stream()
                .allMatch(t -> t.getTicketNo().startsWith("T")));
        assertTrue(captor.getAllValues().stream()
                .allMatch(t -> "VALID".equals(t.getStatus())));
        assertTrue(captor.getAllValues().stream()
                .allMatch(t -> PAID_AT.equals(t.getIssuedAt())));
        assertEquals(1L, captor.getAllValues().get(0).getUserId());
        assertEquals(2L, captor.getAllValues().get(0).getScheduleId());
    }

    @Test
    void returns_empty_without_inserting_when_status_update_misses() {
        when(orderMapper.complete(eq("O-1"), any(LocalDateTime.class))).thenReturn(0);

        List<TicketEntity> tickets = issuer.completeAndIssue("O-1", PAID_AT);

        assertTrue(tickets.isEmpty());
        verifyNoInteractions(ticketMapper);
    }

    @Test
    void throws_when_order_has_no_items() {
        when(orderMapper.complete(eq("O-1"), any(LocalDateTime.class))).thenReturn(1);
        when(orderMapper.findByOrderNo("O-1")).thenReturn(order());
        when(orderItemMapper.findByOrderNo("O-1")).thenReturn(List.of());

        assertThrows(IllegalStateException.class,
                () -> issuer.completeAndIssue("O-1", PAID_AT));

        verifyNoInteractions(ticketMapper);
    }

    private static OrderEntity order() {
        OrderEntity order = new OrderEntity();
        order.setOrderNo("O-1");
        order.setUserId(1L);
        order.setScheduleId(2L);
        order.setStatus(OrderService.STATUS_PENDING);
        return order;
    }

    private static OrderItem item(Long seatId, String price) {
        OrderItem item = new OrderItem();
        item.setOrderNo("O-1");
        item.setSeatId(seatId);
        item.setPrice(new BigDecimal(price));
        return item;
    }
}
```

- [ ] **步骤 2：运行测试验证失败**

运行：`mvn -pl ticket-order-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TicketIssuerTest test`
预期：编译失败，`TicketIssuer`、`OrderMapper.complete`、`OrderMapper.findByOrderNo`、`OrderItemMapper.findByOrderNo` 不存在

- [ ] **步骤 3：给 mapper 增加自定义 SQL**

在 `OrderMapper` 接口末尾追加：

```java
    /**
     * 出票时推进订单：只有 PENDING_PAYMENT 能进入 COMPLETED。
     *
     * 与 markCancelled 同理，用自定义 SQL 避免纯 Mockito 单测的 lambda cache 异常。
     * 状态字符串必须与 OrderService.STATUS_PENDING / STATUS_COMPLETED 保持一致。
     */
    @Update("UPDATE `order` SET status = 'COMPLETED', paid_at = #{paidAt} " +
            "WHERE order_no = #{orderNo} AND status = 'PENDING_PAYMENT'")
    int complete(@Param("orderNo") String orderNo, @Param("paidAt") LocalDateTime paidAt);

    /** 出票后读取订单快照，用于填充票据的 user_id / schedule_id。 */
    @Select("SELECT * FROM `order` WHERE order_no = #{orderNo}")
    OrderEntity findByOrderNo(@Param("orderNo") String orderNo);
```

补充 import：

```java
import java.time.LocalDateTime;
```

在 `OrderItemMapper` 中追加：

```java
    @Select("SELECT id, order_no, seat_id, price FROM order_item WHERE order_no = #{orderNo}")
    List<OrderItem> findByOrderNo(@Param("orderNo") String orderNo);
```

补充 import：

```java
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.util.List;
```

- [ ] **步骤 4：实现 `TicketIssuer`**

```java
package com.ticketcloud.order.service;

import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.entity.OrderItem;
import com.ticketcloud.order.entity.TicketEntity;
import com.ticketcloud.order.mapper.OrderItemMapper;
import com.ticketcloud.order.mapper.OrderMapper;
import com.ticketcloud.order.mapper.TicketMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 出票的本地写入：订单置 COMPLETED + 每个座位插一张票。
 *
 * 单独一个 bean 的唯一理由与 OrderWriter 相同：@Transactional 必须经过代理，
 * 同类内部调用不生效。状态推进与票据插入必须同一事务，
 * 否则会出现「已 COMPLETED 但没有票」的半成品。
 */
@Component
public class TicketIssuer {

    private static final String STATUS_VALID = "VALID";

    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final TicketMapper ticketMapper;

    public TicketIssuer(OrderMapper orderMapper,
                        OrderItemMapper orderItemMapper,
                        TicketMapper ticketMapper) {
        this.orderMapper = orderMapper;
        this.orderItemMapper = orderItemMapper;
        this.ticketMapper = ticketMapper;
    }

    /**
     * @return 本次生成的票据；空列表表示条件 UPDATE 未命中（已出票/已取消/不存在）。
     * @throws IllegalStateException 订单没有明细或订单快照缺失，抛异常让事务回滚并重试
     */
    @Transactional
    public List<TicketEntity> completeAndIssue(String orderNo, LocalDateTime paidAt) {
        if (orderMapper.complete(orderNo, paidAt) == 0) {
            return List.of();
        }

        OrderEntity order = orderMapper.findByOrderNo(orderNo);
        if (order == null) {
            throw new IllegalStateException("订单快照缺失，无法出票 orderNo=" + orderNo);
        }

        List<OrderItem> items = orderItemMapper.findByOrderNo(orderNo);
        if (items.isEmpty()) {
            throw new IllegalStateException("订单无明细，无法出票 orderNo=" + orderNo);
        }

        List<TicketEntity> tickets = new ArrayList<>(items.size());
        for (OrderItem item : items) {
            TicketEntity ticket = new TicketEntity();
            ticket.setTicketNo(generateTicketNo());
            ticket.setOrderNo(orderNo);
            ticket.setUserId(order.getUserId());
            ticket.setScheduleId(order.getScheduleId());
            ticket.setSeatId(item.getSeatId());
            ticket.setPrice(item.getPrice());
            ticket.setStatus(STATUS_VALID);
            ticket.setIssuedAt(paidAt);
            ticketMapper.insert(ticket);
            tickets.add(ticket);
        }
        return tickets;
    }

    /** 票号是凭证，用随机值而不是 orderNo+seatId 派生，避免被枚举。 */
    private String generateTicketNo() {
        return "T" + UUID.randomUUID().toString()
                .replace("-", "")
                .substring(0, 16)
                .toUpperCase();
    }
}
```

- [ ] **步骤 5：运行测试验证通过**

运行：`mvn -pl ticket-order-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TicketIssuerTest test`
预期：3 个测试全部 PASS

- [ ] **步骤 6：展示变更摘要**

列出新增/修改的 mapper 与 `TicketIssuer`，等待用户决定提交。

---

### 任务 3：OrderService 接线与出票事件

**文件：**
- 修改：`ticket-order-service/src/main/java/com/ticketcloud/order/service/OrderService.java`
- 创建：`ticket-order-service/src/main/java/com/ticketcloud/order/config/KafkaTopicConfig.java`
- 测试：`ticket-order-service/src/test/java/com/ticketcloud/order/service/OrderServiceTest.java`

- [ ] **步骤 1：在 `OrderServiceTest` 中编写失败的事件测试并修正构造参数**

在 `OrderServiceTest` 的字段区加入：

```java
    private TicketIssuer ticketIssuer;
```

在 `setUp()` 中加入：

```java
        ticketIssuer = mock(TicketIssuer.class);
```

把 `OrderService` 的构造调用改为（在 `cancelWriter` 之后插入 `ticketIssuer`）：

```java
        orderService = new OrderService(orderMapper, seatClient, movieClient,
                redisson, kafka, new ObjectMapper(), props, chaos, orderWriter, timeoutPublisher,
                cancelWriter, ticketIssuer, new SimpleMeterRegistry());
```

新增测试（放在类末尾、辅助方法之前）：

```java
    @Test
    void complete_and_issue_publishes_tickets_issued_event() {
        TicketEntity ticket = new TicketEntity();
        ticket.setTicketNo("T-1");
        ticket.setOrderNo("O-1");
        ticket.setUserId(1001L);
        ticket.setScheduleId(1L);
        ticket.setSeatId(11L);
        ticket.setIssuedAt(LocalDateTime.now());
        when(ticketIssuer.completeAndIssue(eq("O-1"), any(LocalDateTime.class)))
                .thenReturn(List.of(ticket));

        List<TicketEntity> tickets = orderService.completeAndIssue("O-1", LocalDateTime.now());

        assertEquals(1, tickets.size());
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(kafka).send(eq(OrderService.TOPIC_TICKETS_ISSUED), eq("O-1"), payload.capture());
        assertTrue(payload.getValue().contains("\"event\":\"TICKETS_ISSUED\""));
        assertTrue(payload.getValue().contains("\"ticketNos\":[\"T-1\"]"));
    }

    @Test
    void no_event_is_published_when_no_ticket_was_issued() {
        when(ticketIssuer.completeAndIssue(eq("O-1"), any(LocalDateTime.class)))
                .thenReturn(List.of());

        assertTrue(orderService.completeAndIssue("O-1", LocalDateTime.now()).isEmpty());

        verify(kafka, never()).send(anyString(), anyString(), anyString());
    }
```

补充 import：

```java
import com.ticketcloud.order.entity.TicketEntity;
```

- [ ] **步骤 2：运行测试验证失败**

运行：`mvn -pl ticket-order-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=OrderServiceTest test`
预期：编译失败，`OrderService.completeAndIssue`、`TOPIC_TICKETS_ISSUED` 不存在

- [ ] **步骤 3：修改 `OrderService`**

在常量区追加：

```java
    public static final String TOPIC_TICKETS_ISSUED = "ticket.tickets.issued";
```

字段区追加：

```java
    private final TicketIssuer ticketIssuer;
```

构造器参数追加（放在 `orderCancelWriter` 之后）：

```java
                        TicketIssuer ticketIssuer,
```

构造器赋值追加：

```java
        this.ticketIssuer = ticketIssuer;
```

在 `markPaid(...)` 方法之后**新增** `completeAndIssue(...)`。本任务暂时保留 `markPaid`——`PaymentSucceededConsumer` 仍在调用它，现在删除会导致主源码编译失败；任务 4 切换消费者后再删。

```java
    /**
     * 支付成功：PENDING_PAYMENT → COMPLETED，并为一个座位出一张票。
     *
     * 状态推进与插票在 TicketIssuer 的同一个本地事务里；事务提交后这里才发事件。
     * 返回空列表说明条件 UPDATE 未命中（重复事件/订单已取消/不存在），
     * 由消费者按当前状态决定 ack 还是退款。
     */
    public List<TicketEntity> completeAndIssue(String orderNo, LocalDateTime paidAt) {
        List<TicketEntity> tickets = ticketIssuer.completeAndIssue(orderNo, paidAt);
        if (tickets.isEmpty()) {
            return tickets;
        }

        TicketEntity first = tickets.get(0);
        publish(TOPIC_TICKETS_ISSUED, orderNo, Map.of(
                "event", "TICKETS_ISSUED",
                "orderNo", orderNo,
                "userId", first.getUserId(),
                "scheduleId", first.getScheduleId(),
                "ticketNos", tickets.stream().map(TicketEntity::getTicketNo).toList(),
                "seatIds", tickets.stream().map(TicketEntity::getSeatId).toList(),
                "issuedAt", first.getIssuedAt().toString()));
        return tickets;
    }
```

把 `publish` 改成「按 key 发送」的重载，保留原方法作为委托：

```java
    private void publish(String topic, OrderEntity order, Map<String, Object> payload) {
        publish(topic, order.getOrderNo(), payload);
    }

    private void publish(String topic, String key, Map<String, Object> payload) {
        try {
            kafka.send(topic, key, objectMapper.writeValueAsString(payload));
        } catch (Exception e) {
            // 事件发不出去不应该让业务失败：订单已经创建/取消/出票了，
            // 通知丢失比订单回滚的代价小得多
            log.error("事件发送失败 topic={} key={}", topic, key, e);
        }
    }
```

补充 import：

```java
import com.ticketcloud.order.entity.TicketEntity;
```

- [ ] **步骤 4：创建 order-service 的 `KafkaTopicConfig`**

```java
package com.ticketcloud.order.config;

import com.ticketcloud.order.service.OrderService;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * 显式声明出票事件 topic，不依赖 broker 的 auto-create。
 *
 * DLT 必须显式建：DeadLetterPublishingRecoverer 找不到 topic 时死信投递失败，
 * 消息就真丢了。分区/副本默认值与 payment-service 保持一致。
 */
@Configuration
public class KafkaTopicConfig {

    private static final String DLT_SUFFIX = ".DLT";

    @Bean
    public NewTopic ticketsIssuedTopic(
            @Value("${ticket.kafka.topic.partitions:3}") int partitions,
            @Value("${ticket.kafka.topic.replicas:1}") int replicas,
            @Value("${ticket.kafka.topic.retention-ms:604800000}") long retentionMs) {
        return build(OrderService.TOPIC_TICKETS_ISSUED, partitions, replicas, retentionMs);
    }

    @Bean
    public NewTopic ticketsIssuedDltTopic(
            @Value("${ticket.kafka.topic.partitions:3}") int partitions,
            @Value("${ticket.kafka.topic.replicas:1}") int replicas,
            @Value("${ticket.kafka.topic.dlt-retention-ms:2592000000}") long retentionMs) {
        return build(OrderService.TOPIC_TICKETS_ISSUED + DLT_SUFFIX,
                partitions, replicas, retentionMs);
    }

    private NewTopic build(String name, int partitions, int replicas, long retentionMs) {
        return TopicBuilder.name(name)
                .partitions(partitions)
                .replicas(replicas)
                .config(TopicConfig.RETENTION_MS_CONFIG, Long.toString(retentionMs))
                .build();
    }
}
```

- [ ] **步骤 5：运行测试验证通过**

运行：`mvn -pl ticket-order-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=OrderServiceTest test`
预期：全部 PASS

- [ ] **步骤 6：展示变更摘要**

列出 `OrderService`、`KafkaTopicConfig`、`OrderServiceTest` 的改动，等待用户决定提交。

---

### 任务 4：支付消费者改调出票

**文件：**
- 修改：`ticket-order-service/src/main/java/com/ticketcloud/order/consumer/PaymentSucceededConsumer.java`
- 修改：`ticket-order-service/src/main/java/com/ticketcloud/order/service/OrderService.java`（删除 `markPaid`）
- 测试：`ticket-order-service/src/test/java/com/ticketcloud/order/consumer/PaymentSucceededConsumerTest.java`

- [ ] **步骤 1：更新测试**

在 `PaymentSucceededConsumerTest` 中新增辅助方法：

```java
    private static List<TicketEntity> tickets() {
        TicketEntity ticket = new TicketEntity();
        ticket.setTicketNo("T-1");
        ticket.setOrderNo("O-1");
        ticket.setUserId(1001L);
        ticket.setScheduleId(2L);
        ticket.setSeatId(11L);
        return List.of(ticket);
    }
```

把每个 `when(orderService.markPaid(...))` 替换为：

```java
        when(orderService.completeAndIssue(eq("O-1"), any(LocalDateTime.class))).thenReturn(tickets());
```

成功路径以外的用例返回 `List.of()`，并把 `verify(orderService).markPaid(...)` 改为：

```java
        verify(orderService).completeAndIssue(eq("O-1"), any(LocalDateTime.class));
```

把第一个测试改名为：

```java
    void first_delivery_transitions_to_completed_and_issues_tickets() throws Exception {
```

补充 import：

```java
import com.ticketcloud.order.entity.TicketEntity;
import java.util.List;
```

- [ ] **步骤 2：运行测试验证失败**

运行：`mvn -pl ticket-order-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PaymentSucceededConsumerTest test`
预期：测试失败——消费者仍在调用 `markPaid`，mock 的 `completeAndIssue` 不会被执行，成功用例无法 ack

- [ ] **步骤 3：修改消费者**

把 `onPaymentSucceeded` 的开头：

```java
        if (orderService.markPaid(orderNo, LocalDateTime.now())) {
            log.info("订单已支付 orderNo={}", orderNo);
            ack.acknowledge();
            return;
        }
```

替换为：

```java
        List<TicketEntity> tickets =
                orderService.completeAndIssue(orderNo, LocalDateTime.now());
        if (!tickets.isEmpty()) {
            log.info("订单已支付并出票 orderNo={} tickets={}", orderNo, tickets.size());
            ack.acknowledge();
            return;
        }
```

补充 import：

```java
import com.ticketcloud.order.entity.TicketEntity;
import java.util.List;
```

同时更新类注释：`PENDING_PAYMENT → PAID` 改为 `PENDING_PAYMENT → COMPLETED（并出票）`。

消费者切换完成后，删除 `OrderService.markPaid(...)`（此时已无调用方），并确认 `mvn -pl ticket-order-service -am -q -DskipTests compile` 通过。

- [ ] **步骤 4：运行测试验证通过**

运行：`mvn -pl ticket-order-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=PaymentSucceededConsumerTest test`
预期：全部 PASS

- [ ] **步骤 5：展示变更摘要**

列出消费者与测试改动，等待用户决定提交。

---

### 任务 5：票据查询 API

**文件：**
- 创建：`ticket-order-service/src/main/java/com/ticketcloud/order/dto/TicketResponse.java`
- 创建：`ticket-order-service/src/main/java/com/ticketcloud/order/service/TicketService.java`
- 创建：`ticket-order-service/src/main/java/com/ticketcloud/order/controller/TicketController.java`
- 测试：`ticket-order-service/src/test/java/com/ticketcloud/order/service/TicketServiceTest.java`

- [ ] **步骤 1：编写失败的测试**

```java
package com.ticketcloud.order.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.order.dto.TicketResponse;
import com.ticketcloud.order.entity.TicketEntity;
import com.ticketcloud.order.mapper.TicketMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TicketServiceTest {

    private TicketMapper ticketMapper;
    private OrderService orderService;
    private TicketService ticketService;

    @BeforeEach
    void setUp() {
        ticketMapper = mock(TicketMapper.class);
        orderService = mock(OrderService.class);
        ticketService = new TicketService(ticketMapper, orderService);
    }

    @Test
    void lists_current_user_tickets() {
        when(ticketMapper.findByUserId(1L)).thenReturn(List.of(ticket()));

        List<TicketResponse> result = ticketService.listByUser(1L);

        assertEquals(1, result.size());
        assertEquals("T-1", result.get(0).getTicketNo());
        assertEquals(new BigDecimal("45.00"), result.get(0).getPrice());
        verify(ticketMapper).findByUserId(1L);
    }

    @Test
    void order_query_checks_ownership_before_reading_tickets() {
        ticketService.listByOrder(1L, "O-1");

        verify(orderService).getByOrderNo(1L, "O-1");
        verify(ticketMapper).findByOrderNo("O-1");
    }

    @Test
    void foreign_order_propagates_forbidden_without_querying_tickets() {
        doThrow(new BusinessException(ResultCode.FORBIDDEN, "无权查看该订单"))
                .when(orderService).getByOrderNo(2L, "O-1");

        assertThrows(BusinessException.class,
                () -> ticketService.listByOrder(2L, "O-1"));

        verifyNoInteractions(ticketMapper);
    }

    private static TicketEntity ticket() {
        TicketEntity ticket = new TicketEntity();
        ticket.setTicketNo("T-1");
        ticket.setOrderNo("O-1");
        ticket.setUserId(1L);
        ticket.setScheduleId(2L);
        ticket.setSeatId(11L);
        ticket.setPrice(new BigDecimal("45.00"));
        ticket.setStatus("VALID");
        ticket.setIssuedAt(LocalDateTime.now());
        return ticket;
    }
}
```

- [ ] **步骤 2：运行测试验证失败**

运行：`mvn -pl ticket-order-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TicketServiceTest test`
预期：编译失败，`TicketResponse`、`TicketService` 不存在

- [ ] **步骤 3：创建 `TicketResponse`**

```java
package com.ticketcloud.order.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class TicketResponse {

    private String ticketNo;
    private String orderNo;
    private Long scheduleId;
    private Long seatId;
    private BigDecimal price;
    private String status;
    private LocalDateTime issuedAt;

    public String getTicketNo() { return ticketNo; }
    public void setTicketNo(String ticketNo) { this.ticketNo = ticketNo; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public Long getSeatId() { return seatId; }
    public void setSeatId(Long seatId) { this.seatId = seatId; }
    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getIssuedAt() { return issuedAt; }
    public void setIssuedAt(LocalDateTime issuedAt) { this.issuedAt = issuedAt; }
}
```

- [ ] **步骤 4：创建 `TicketService`**

```java
package com.ticketcloud.order.service;

import com.ticketcloud.order.dto.TicketResponse;
import com.ticketcloud.order.entity.TicketEntity;
import com.ticketcloud.order.mapper.TicketMapper;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class TicketService {

    private final TicketMapper ticketMapper;
    private final OrderService orderService;

    public TicketService(TicketMapper ticketMapper, OrderService orderService) {
        this.ticketMapper = ticketMapper;
        this.orderService = orderService;
    }

    public List<TicketResponse> listByUser(Long userId) {
        return ticketMapper.findByUserId(userId).stream()
                .map(TicketService::toResponse)
                .toList();
    }

    /**
     * 复用订单查询做归属校验：不存在 404、非本人 403，与订单接口语义一致。
     * 校验通过后再读票据，避免票据接口变成越权查询入口。
     */
    public List<TicketResponse> listByOrder(Long userId, String orderNo) {
        orderService.getByOrderNo(userId, orderNo);
        return ticketMapper.findByOrderNo(orderNo).stream()
                .map(TicketService::toResponse)
                .toList();
    }

    private static TicketResponse toResponse(TicketEntity ticket) {
        TicketResponse r = new TicketResponse();
        r.setTicketNo(ticket.getTicketNo());
        r.setOrderNo(ticket.getOrderNo());
        r.setScheduleId(ticket.getScheduleId());
        r.setSeatId(ticket.getSeatId());
        r.setPrice(ticket.getPrice());
        r.setStatus(ticket.getStatus());
        r.setIssuedAt(ticket.getIssuedAt());
        return r;
    }
}
```

- [ ] **步骤 5：创建 `TicketController`**

```java
package com.ticketcloud.order.controller;

import com.ticketcloud.common.context.UserContext;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.order.dto.TicketResponse;
import com.ticketcloud.order.service.TicketService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/order")
public class TicketController {

    private final TicketService ticketService;

    public TicketController(TicketService ticketService) {
        this.ticketService = ticketService;
    }

    /** 字面量 /tickets/my 优先于 /{orderNo}，不会与订单详情冲突。 */
    @GetMapping("/tickets/my")
    public Result<List<TicketResponse>> myTickets(HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(ticketService.listByUser(userId));
    }

    @GetMapping("/{orderNo}/tickets")
    public Result<List<TicketResponse>> orderTickets(@PathVariable String orderNo,
                                                     HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(ticketService.listByOrder(userId, orderNo));
    }
}
```

- [ ] **步骤 6：运行测试验证通过**

运行：`mvn -pl ticket-order-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=TicketServiceTest test`
预期：3 个测试全部 PASS

- [ ] **步骤 7：展示变更摘要**

列出 DTO/Service/Controller 与测试，等待用户决定提交。

---

### 任务 6：notification-service 改订阅出票事件

**文件：**
- 修改：`ticket-notification-service/src/main/java/com/ticketcloud/notification/consumer/NotificationConsumer.java`
- 修改：`ticket-notification-service/src/test/java/com/ticketcloud/notification/consumer/NotificationConsumerTest.java`

- [ ] **步骤 1：更新测试**

把测试中的 `onPaymentSucceeded(...)` 全部替换为 `onTicketsIssued(...)`：

```java
        new NotificationConsumer(redisson, new ObjectMapper())
                .onTicketsIssued("{\"orderNo\":\"N2\"}", ack);
```

```java
        new NotificationConsumer(redisson, new ObjectMapper())
                .onTicketsIssued("{\"orderNo\":\"N3\"}", ack);
```

- [ ] **步骤 2：运行测试验证失败**

运行：`mvn -pl ticket-notification-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=NotificationConsumerTest test`
预期：编译失败，`onTicketsIssued` 不存在

- [ ] **步骤 3：修改消费者**

把原来的 `onPaymentSucceeded` 方法替换为：

```java
    @KafkaListener(topics = "ticket.tickets.issued")
    public void onTicketsIssued(String payload, Acknowledgment ack) throws Exception {
        handle("TICKET_ISSUED", payload);
        ack.acknowledge();
    }
```

类注释补充一句：

```java
/**
 * 出票通知只在订单真正出票后发送：order-service 发布 ticket.tickets.issued，
 * 这里消费并记录。支付成功本身不再触发「已出票」文案。
 */
```

- [ ] **步骤 4：运行测试验证通过**

运行：`mvn -pl ticket-notification-service -am -q -Dsurefire.failIfNoSpecifiedTests=false -Dtest=NotificationConsumerTest test`
预期：3 个测试全部 PASS

- [ ] **步骤 5：展示变更摘要**

列出消费者与测试改动，等待用户决定提交。

---

### 任务 7：前端类型与 API 层

**文件：**
- 修改：`frontend/src/types/api.ts`
- 修改：`frontend/src/types/view.ts`
- 创建：`frontend/src/api/tickets.ts`

- [ ] **步骤 1：扩展 `types/api.ts`**

在 `OrderResponse` 之后追加：

```ts
export type TicketStatus = 'VALID' | 'USED' | 'REFUNDED'

export interface TicketResponse {
  ticketNo: string
  orderNo: string
  scheduleId: number
  seatId: number
  price: number
  status: TicketStatus
  issuedAt: string
}
```

- [ ] **步骤 2：扩展 `types/view.ts`**

在 `OrderView` 之后追加：

```ts
/** 票据展示模型：TicketResponse 不含影片名、场次和座位行列，由 useTicketView 拼装。 */
export interface TicketView {
  ticket: TicketResponse
  schedule: ScheduleDetail | null
  seatLabel: string
}
```

补充 import：

```ts
import type { TicketResponse } from './api'
```

- [ ] **步骤 3：创建 `api/tickets.ts`**

```ts
import { http } from './request'
import type { TicketResponse } from '@/types/api'

export function getMyTickets(): Promise<TicketResponse[]> {
  return http.get<TicketResponse[]>('/order/tickets/my')
}

export function getOrderTickets(orderNo: string): Promise<TicketResponse[]> {
  return http.get<TicketResponse[]>(
    `/order/${encodeURIComponent(orderNo)}/tickets`,
  )
}
```

- [ ] **步骤 4：类型检查**

运行：`cd C:/java/workspace/AICoding/ticket_cloud/frontend && npm run typecheck`
预期：无类型错误

- [ ] **步骤 5：展示变更摘要**

列出类型与 API 文件，等待用户决定提交。

---

### 任务 8：票夹页面与导航

**文件：**
- 创建：`frontend/src/composables/useTicketView.ts`
- 创建：`frontend/src/components/ticket/TicketCard.vue`
- 创建：`frontend/src/views/ticket/TicketListView.vue`
- 修改：`frontend/src/router/index.ts`
- 修改：`frontend/src/components/common/AppHeader.vue`

- [ ] **步骤 1：创建 `useTicketView`**

```ts
import { ref, shallowRef } from 'vue'
import type { ScheduleDetail, SeatView, TicketResponse } from '@/types/api'
import type { TicketView } from '@/types/view'
import { useScheduleCacheStore } from '@/stores/scheduleCache'
import { seatLabel } from '@/utils/format'

/** 把票据拼成可展示模型：补场次详情和座位行列，单个请求失败时降级。 */
export function useTicketView() {
  const cache = useScheduleCacheStore()
  const views = shallowRef<TicketView[]>([])
  const loading = ref(false)

  async function build(tickets: TicketResponse[]): Promise<void> {
    loading.value = true
    try {
      const scheduleIds = [...new Set(tickets.map((t) => t.scheduleId))]
      const schedules = new Map<number, ScheduleDetail | null>()
      const seats = new Map<number, Map<number, SeatView>>()

      await Promise.all(
        scheduleIds.map(async (scheduleId) => {
          const [scheduleResult, seatMapResult] = await Promise.allSettled([
            cache.fetchSchedule(scheduleId),
            cache.fetchSeatMap(scheduleId),
          ])
          schedules.set(
            scheduleId,
            scheduleResult.status === 'fulfilled' ? scheduleResult.value : null,
          )
          seats.set(
            scheduleId,
            new Map(
              (seatMapResult.status === 'fulfilled'
                ? seatMapResult.value.seats
                : []
              ).map((seat) => [seat.seatId, seat]),
            ),
          )
        }),
      )

      views.value = tickets.map((ticket) => {
        const seat = seats.get(ticket.scheduleId)?.get(ticket.seatId)
        return {
          ticket,
          schedule: schedules.get(ticket.scheduleId) ?? null,
          seatLabel: seat
            ? seatLabel(seat.rowNo, seat.colNo)
            : '座位信息不可用',
        }
      })
    } finally {
      loading.value = false
    }
  }

  return { views, loading, build }
}
```

- [ ] **步骤 2：创建 `TicketCard.vue`**

```vue
<script setup lang="ts">
import { onMounted, ref } from 'vue'
import QRCode from 'qrcode'
import type { TicketStatus } from '@/types/api'
import type { TicketView } from '@/types/view'
import { formatDateTime, formatMoney } from '@/utils/format'

const props = defineProps<{ view: TicketView }>()

const qrDataUrl = ref('')

const STATUS_LABEL: Record<TicketStatus, string> = {
  VALID: '待使用',
  USED: '已使用',
  REFUNDED: '已退票',
}

onMounted(async () => {
  try {
    qrDataUrl.value = await QRCode.toDataURL(props.view.ticket.ticketNo, {
      width: 160,
      margin: 1,
    })
  } catch {
    qrDataUrl.value = ''
  }
})
</script>

<template>
  <article class="ticket-card">
    <div class="ticket-main">
      <div class="ticket-head">
        <h3>{{ view.schedule?.movieTitle || '场次信息不可用' }}</h3>
        <span class="ticket-status">{{ STATUS_LABEL[view.ticket.status] }}</span>
      </div>

      <p v-if="view.schedule" class="meta">
        {{ formatDateTime(view.schedule.startTime) }} ·
        {{ view.schedule.cinemaName || '影院信息不可用' }} ·
        {{ view.schedule.hallName }}
      </p>
      <p v-else class="meta is-error">场次信息加载失败</p>

      <dl class="ticket-info">
        <div>
          <dt>座位</dt>
          <dd>{{ view.seatLabel }}</dd>
        </div>
        <div>
          <dt>票号</dt>
          <dd class="ticket-no">{{ view.ticket.ticketNo }}</dd>
        </div>
        <div>
          <dt>票价</dt>
          <dd>{{ formatMoney(view.ticket.price) }}</dd>
        </div>
      </dl>
    </div>

    <div class="ticket-qr">
      <img v-if="qrDataUrl" :src="qrDataUrl" alt="电子票二维码" />
      <span v-else class="qr-placeholder">二维码生成失败</span>
    </div>
  </article>
</template>

<style scoped>
.ticket-card {
  display: flex;
  gap: 20px;
  justify-content: space-between;
  padding: 20px;
  background: var(--tc-surface);
  border: 1px solid var(--tc-line);
  border-radius: var(--tc-radius);
  box-shadow: var(--tc-shadow-sm);
}

.ticket-main {
  min-width: 0;
}

.ticket-head {
  display: flex;
  align-items: center;
  gap: 12px;
}

.ticket-head h3 {
  font-size: 18px;
  font-weight: 700;
}

.ticket-status {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--tc-brand);
  color: #14161a;
  font-size: 12px;
  font-weight: 700;
}

.meta {
  margin-top: 8px;
  color: var(--tc-ink-3);
  font-size: 13px;
}

.meta.is-error {
  color: var(--tc-danger);
}

.ticket-info {
  display: grid;
  gap: 8px;
  margin: 16px 0 0;
}

.ticket-info > div {
  display: flex;
  gap: 12px;
  font-size: 14px;
}

.ticket-info dt {
  flex: 0 0 56px;
  color: var(--tc-ink-3);
}

.ticket-info dd {
  margin: 0;
  color: var(--tc-ink-2);
}

.ticket-no {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  word-break: break-all;
}

.ticket-qr {
  flex: 0 0 160px;
  display: grid;
  place-items: center;
}

.ticket-qr img {
  width: 160px;
  height: 160px;
}

.qr-placeholder {
  color: var(--tc-ink-3);
  font-size: 12px;
}

@media (max-width: 640px) {
  .ticket-card {
    flex-direction: column-reverse;
  }

  .ticket-qr {
    flex-basis: auto;
  }
}
</style>
```

- [ ] **步骤 3：创建 `TicketListView.vue`**

```vue
<script setup lang="ts">
import { computed, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Refresh } from '@element-plus/icons-vue'
import { getMyTickets } from '@/api/tickets'
import { useAsync } from '@/composables/useAsync'
import { useTicketView } from '@/composables/useTicketView'
import TicketCard from '@/components/ticket/TicketCard.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import PageError from '@/components/common/PageError.vue'
import PageLoading from '@/components/common/PageLoading.vue'

const router = useRouter()
const { data, loading, error, refresh } = useAsync(getMyTickets)
const { views, build } = useTicketView()

watch(
  data,
  (tickets) => {
    if (tickets) void build(tickets)
  },
  { immediate: true },
)

const total = computed(() => views.value.length)
</script>

<template>
  <div class="tc-container">
    <header class="page-head">
      <div>
        <h1>我的票夹</h1>
        <p v-if="!loading && !error">共 {{ total }} 张电子票</p>
      </div>
      <el-button :icon="Refresh" :loading="loading" @click="refresh">
        刷新
      </el-button>
    </header>

    <PageLoading v-if="loading" variant="detail" :rows="4" />

    <PageError v-else-if="error" :message="error.message" @retry="refresh" />

    <EmptyState
      v-else-if="!views.length"
      description="还没有电子票，支付成功后会在这里生成"
      action-text="去看看电影"
      @action="router.push('/')"
    />

    <div v-else class="ticket-grid">
      <TicketCard
        v-for="item in views"
        :key="item.ticket.ticketNo"
        :view="item"
      />
    </div>
  </div>
</template>

<style scoped>
.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 20px;
}

.page-head h1 {
  font-size: clamp(24px, 3vw, 32px);
  letter-spacing: -0.02em;
}

.page-head p {
  color: var(--tc-ink-3);
  margin-top: 4px;
}

.ticket-grid {
  display: grid;
  gap: 16px;
}
</style>
```

- [ ] **步骤 4：注册路由**

在 `frontend/src/router/index.ts` 的 `children` 中、`profile` 之前插入：

```ts
      {
        path: 'tickets',
        name: 'ticket-list',
        component: () => import('@/views/ticket/TicketListView.vue'),
        meta: { requiresAuth: true, title: '我的票夹' },
      },
```

- [ ] **步骤 5：导航入口**

`frontend/src/components/common/AppHeader.vue`：

`handleCommand` 中追加：

```ts
  if (command === 'tickets') void router.push('/tickets')
```

桌面导航追加：

```html
        <router-link v-if="auth.isLoggedIn" to="/tickets" class="nav-link">
          我的票夹
        </router-link>
```

下拉菜单追加：

```html
                <el-dropdown-item command="tickets">我的票夹</el-dropdown-item>
```

移动端抽屉追加：

```html
        <button
          v-if="auth.isLoggedIn"
          class="drawer-link"
          type="button"
          @click="navigate('/tickets')"
        >
          我的票夹
        </button>
```

- [ ] **步骤 6：类型检查与构建**

运行：`cd C:/java/workspace/AICoding/ticket_cloud/frontend && npm run typecheck`
预期：无类型错误

运行：`cd C:/java/workspace/AICoding/ticket_cloud/frontend && npm run build`
预期：构建成功

- [ ] **步骤 7：展示变更摘要**

列出新增页面/组件/路由/导航，等待用户决定提交。

---

### 任务 9：订单详情票据区块与状态文案

**文件：**
- 修改：`frontend/src/views/order/OrderDetailView.vue`
- 修改：`frontend/src/utils/status.ts`
- 修改：`frontend/src/components/order/OrderStatusSteps.vue`
- 修改：`frontend/src/views/order/OrderListView.vue`

- [ ] **步骤 1：订单详情加载票据**

在 `OrderDetailView.vue` 的 `<script setup>` 中把第一行改为：

```ts
import { computed, ref, watch } from 'vue'
```

再追加：

```ts
import { getOrderTickets } from '@/api/tickets'
import type { TicketResponse } from '@/types/api'
import type { TicketView } from '@/types/view'
import TicketCard from '@/components/ticket/TicketCard.vue'
```

在 `const statusMeta = computed(...)` 定义之后追加：

```ts
const tickets = ref<TicketResponse[]>([])

watch(
  order,
  async (value) => {
    if (value?.status === 'COMPLETED') {
      tickets.value = await getOrderTickets(value.orderNo).catch(() => [])
    } else {
      tickets.value = []
    }
  },
  { immediate: true },
)

const ticketViews = computed<TicketView[]>(() => {
  const current = view.value
  return tickets.value.map((ticket) => ({
    ticket,
    schedule: current?.schedule ?? null,
    seatLabel:
      current?.seats.find((seat) => seat.seatId === ticket.seatId)?.label ??
      '座位信息不可用',
  }))
})
```

- [ ] **步骤 2：详情页模板增加票据区块**

在详情卡片 `</section>` 之后、`</template>` 之前插入：

```html
      <section
        v-if="order.status === 'COMPLETED' && ticketViews.length"
        class="tickets-card tc-card"
      >
        <h2 class="tickets-title">电子票</h2>
        <div class="ticket-grid">
          <TicketCard
            v-for="item in ticketViews"
            :key="item.ticket.ticketNo"
            :view="item"
          />
        </div>
      </section>
```

在 `<style scoped>` 末尾追加：

```css
.tickets-card {
  padding: 24px;
  margin-top: 16px;
}

.tickets-title {
  font-size: 18px;
  font-weight: 700;
  margin-bottom: 16px;
}

.ticket-grid {
  display: grid;
  gap: 16px;
}

@media (max-width: 640px) {
  .tickets-card {
    padding: 18px;
  }
}
```

- [ ] **步骤 3：更新状态文案**

`frontend/src/utils/status.ts` 中 `COMPLETED` 改为：

```ts
  COMPLETED: {
    label: '已出票',
    type: 'success',
    hint: '电子票已生成，请凭票入场',
  },
```

`frontend/src/components/order/OrderStatusSteps.vue` 中把第三个步骤标题改为：

```html
    <el-step title="出票完成" />
```

`frontend/src/views/order/OrderListView.vue` 的 tabs 中把：

```ts
  { label: '已完成', value: 'COMPLETED' },
```

改为：

```ts
  { label: '已出票', value: 'COMPLETED' },
```

- [ ] **步骤 4：类型检查与构建**

运行：`cd C:/java/workspace/AICoding/ticket_cloud/frontend && npm run typecheck`
预期：无类型错误

运行：`cd C:/java/workspace/AICoding/ticket_cloud/frontend && npm run build`
预期：构建成功

- [ ] **步骤 5：展示变更摘要**

列出详情页、状态文案与步骤条改动，等待用户决定提交。

---

### 任务 10：文档更新与全量验证

**文件：**
- 修改：`docs/superpowers/specs/2026-10-14-ticket-cloud-design.md`

- [ ] **步骤 1：更新状态机**

把设计文档 4.4 节的状态机：

```text
PENDING_PAYMENT ──支付成功──> PAID ──出票完成──> COMPLETED
```

改为：

```text
PENDING_PAYMENT ──支付成功（同事务出票）──> COMPLETED
PAID 为历史兼容状态：旧数据仍可读取，新流程不再写入
```

- [ ] **步骤 2：更新支付与出票流程**

把 5.2 节中 order-service 的消费描述：

```text
  │     order: PENDING_PAYMENT → PAID
```

改为：

```text
  │     order: PENDING_PAYMENT → COMPLETED（同事务为每个座位写 ticket）
  │     发 ticket.tickets.issued（notification 消费后记录出票通知）
```

- [ ] **步骤 3：后端全量测试**

运行：

```bash
mvn -pl ticket-order-service,ticket-notification-service -am -q test
```

预期：两个模块全部测试 PASS

- [ ] **步骤 4：前端全量构建**

运行：

```bash
cd C:/java/workspace/AICoding/ticket_cloud/frontend
npm run typecheck
npm run build
```

预期：类型检查与构建都成功

- [ ] **步骤 5：本地联调验证（清库重来）**

```bash
cd C:/java/workspace/AICoding/ticket_cloud
docker compose -f docker/docker-compose.yml down -v
docker compose -f docker/docker-compose.yml up -d
```

验证顺序：

1. 登录 → 选座下单 → 支付（mock 微信）
2. `GET /api/order/{orderNo}` 返回 `status = COMPLETED`
3. `GET /api/order/tickets/my` 返回每个座位一张票，`status = VALID`
4. `GET /api/order/{orderNo}/tickets` 返回同一批票据
5. notification-service 日志出现 `TICKET_ISSUED`，payload 带 `ticketNos`
6. 前端「我的票夹」页面能看到票号与二维码，「我的订单」中该订单显示「已出票」

- [ ] **步骤 6：展示最终变更摘要**

汇总所有改动、测试结果与联调结果，等待用户决定提交。

---

## 完成标准

- [ ] 支付成功事件只推进一次：`PENDING_PAYMENT → COMPLETED`，重复事件不会重复出票
- [ ] `order_item` 有几行就生成几张 `VALID` 票据，票号全局唯一
- [ ] 出票失败时订单回滚回 `PENDING_PAYMENT`，由 Kafka 重试；连续失败进入 `.DLT`
- [ ] 已取消订单收到支付事件仍然全额退款，不产生票据
- [ ] `ticket.tickets.issued` 在事务提交后发布，通知内容带真实票号
- [ ] 两个查询接口有归属校验，非本人访问返回 403
- [ ] 前端能展示票据列表、订单详情票据区块与二维码
- [ ] `mvn -pl ticket-order-service,ticket-notification-service -am -q test` 全绿
- [ ] `npm run typecheck` 与 `npm run build` 通过
