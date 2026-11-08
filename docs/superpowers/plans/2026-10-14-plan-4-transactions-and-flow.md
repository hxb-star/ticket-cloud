# ticket_cloud 计划 4：分布式事务与流量治理（Seata + Sentinel） 实现计划

> **面向 AI 代理的工作者：** 必需子技能：使用 superpowers:subagent-driven-development（推荐）或 superpowers:executing-plans 逐任务实现此计划。步骤使用复选框（`- [ ]`）语法来跟踪进度。

**目标：** 用 Seata 的全局事务替换掉计划 3 里不可靠的手动补偿；用 Sentinel 在网关、热点参数、服务调用三个层次加上真实的流量防护。

**架构：** order-service 作为 TM（事务发起方），seat-service 与 user-service 作为 RM（分支方），三者各自连独立 schema。Seata AT 模式通过各库的 `undo_log` 做反向补偿。Sentinel 的规则最终持久化到 Nacos，应用启动时拉取——不再依赖 Dashboard 内存，重启不丢。

**技术栈：** Seata 2.5.0（`org.apache.seata` groupId）/ Sentinel 1.8.9 / Nacos 3.0.3 / Spring Boot 3.5.16

**依据规格：** `docs/superpowers/specs/2026-10-14-ticket-cloud-design.md`

**前置：**
- 计划 1、2、3 已完成
- Docker Desktop 运行中，7 个中间件 Up
- **8 个微服务当前也在运行**，本计划会重启其中几个

---

## 已核实的版本与配置事实

全部通过 Maven Central 与 jar 内配置元数据核实，不是凭记忆。

| 事实 | 结论 |
|---|---|
| Seata 2.x 的 groupId | **`org.apache.seata`**，不是 `io.seata`。`io.seata:seata-spring-boot-starter:2.5.0` 是 **404** |
| SCA seata starter | `spring-cloud-starter-alibaba-seata:2025.0.0.0` → 传递 `org.apache.seata:seata-spring-boot-starter:2.5.0` |
| SCA seata starter 的其他依赖 | POM 里声明了 `spring-boot-starter-web` 和 `spring-cloud-starter-alibaba-sentinel`，但**两个都是 `<optional>true</optional>`**，不传递。所以：① 网关照理不会因 Seata 被拉起 Tomcat；② **order 服务不会自动获得 Sentinel**，要显式加——实测第一次就踩了这个 |
| Seata 客户端属性 | `seata.enabled`(true) / `seata.application-id`(默认取 spring.application.name) / `seata.tx-service-group`(无默认，必填) / `seata.enable-auto-data-source-proxy`(true) / `seata.data-source-proxy-mode`(AT) / `seata.service.vgroup-mapping`(无默认，必填) |
| Sentinel Feign 开关 | **`feign.sentinel.enabled`**（默认 false），不是 `spring.cloud.openfeign.sentinel.enabled` |
| Sentinel 其余关键项 | `spring.cloud.sentinel.enabled`(true) / `eager`(false，建议 true) / `transport.dashboard` / `datasource` |
| Sentinel 网关适配器 | SCA 的 `spring-cloud-alibaba-sentinel-gateway` 带 `sentinel-spring-cloud-gateway-v6x-adapter:1.8.9`，但它**不带** `spring-cloud-starter-alibaba-sentinel`，两个都要加 |
| Seata 客户端的注册方式 | **改用 `file` 注册中心**，`vgroup-mapping.ticket_tx_group = default`、`grouplist.default = 127.0.0.1:8091`。原因见下一节 |

### ⚠ 重要：Seata 客户端不能用 Nacos 注册中心（已实测）

计划最初写的是 `registry.type: nacos`，指向 Nacos 里的 `seata-server`。**实测跑不通**：

```
no available service found in cluster 'DEFAULT'
```

但 Nacos 里确实能查到 `seata-server` 注册在 `SEATA_GROUP` 下。根因是**客户端版本冲突**：

| 组件 | nacos-client 版本 |
|---|---|
| Seata 2.5.0 的 `seata-all`（编译时依赖） | **1.4.6**（provided scope） |
| 本项目 classpath（SCA 的 nacos-discovery 带入） | **3.0.3** |

Seata 的 `NacosRegistryServiceImpl` 按 1.4.6 的命名 API 编写，跑在 3.0.3 客户端上查不到实例，且**不抛异常、只返回空**——所以报错信息完全指不向版本问题。

升级 Seata 也没用：2.6.0 的 `seata-all` 依然依赖 nacos-client 1.4.6。

**采用的解法：改用 Seata 的 `file` 注册中心**，直接给出 TC 地址。

```yaml
seata:
  enabled: true
  application-id: ${spring.application.name}
  tx-service-group: ticket_tx_group
  registry:
    type: file
  service:
    # vgroup-mapping 的键是「事务组」，值是「集群名」；
    # grouplist 再按集群名给地址。两者必须对上。
    vgroup-mapping:
      ticket_tx_group: default
    grouplist:
      default: 127.0.0.1:8091
```

**最容易写错的一处**：`grouplist` 的键是**集群名**（`default`），不是事务组名。写成 `grouplist.ticket_tx_group` 会让 lookup 返回空列表，症状是 `Failed to get available servers`。

**代价**：TC 地址写死。对单机学习项目完全够用；生产环境里如果 Seata 版本与 Nacos 客户端兼容，还是应该用注册中心。这也是一条可以写进简历的真实踩坑经历。

**Seata Server 自己的注册配置不用改**——它继续注册到 Nacos。客户端用 file 直连后，服务端注册到哪已经不影响客户端了。

---

## 任务 1：Seata 全局事务

**文件：**
- 修改：`ticket-user-service/pom.xml`、`ticket-seat-service/pom.xml`、`ticket-order-service/pom.xml`（加 seata starter）
- 修改：三个服务的 `application.yml`（加 seata 段）
- 修改：`ticket-order-service/.../service/OrderService.java`（`@GlobalTransactional` + 删除手动补偿）
- 创建：`ticket-order-service/.../service/OrderWriter.java`（让本地事务真正生效）
- 创建：`ticket-order-service/.../config/ChaosProperties.java`
- 修改：`ticket-order-service/.../service/OrderServiceTest.java`（补偿测试改为异常传播测试）

### 为什么 `@GlobalTransactional` 必须放在 `create()` 而不是 `doCreate()`

`doCreate()` 是 `create()` 里的 **同类内部调用**（`this.doCreate(...)`）。Spring AOP 的代理对自调用不生效——注解会静默失效，全局事务根本不会开启。

这和计划 3 里 `saveOrder()` 的 `@Transactional` 是同一个坑。区别是那次我明确写了注释说它不生效，这次必须真正生效，所以只能放在**从 Controller 经过代理调进来的那个方法**上。

**代价**：Redisson 的用户锁会被包进全局事务里。可以接受——锁在 `finally` 里释放，且它本来就是为了防重复下单。

- [x] **步骤 1：给三个服务加 Seata 依赖**

在 `ticket-user-service/pom.xml`、`ticket-seat-service/pom.xml`、`ticket-order-service/pom.xml` 的 `<dependencies>` 里各加：

```xml
    <!-- Seata。注意 groupId 是 org.apache.seata（2.x 起从 io.seata 迁移），
         但依赖坐标由 SCA 管理，这里不写版本号。
         副作用：它还会传递 spring-boot-starter-web 和 sentinel starter。
         对这三个 Servlet 服务无影响；但网关绝不能加，否则 Tomcat 会被拉起。 -->
    <dependency>
      <groupId>com.alibaba.cloud</groupId>
      <artifactId>spring-cloud-starter-alibaba-seata</artifactId>
    </dependency>
```

**不要**给 gateway / movie / payment / notification 加——它们不参与分布式事务。

- [x] **步骤 2：三个服务的 application.yml 加 Seata 配置**

在每个服务（user / seat / order）的 `application.yml` 末尾追加：

```yaml
seata:
  enabled: true
  application-id: ${spring.application.name}
  tx-service-group: ticket_tx_group
  registry:
    # ⚠ 用 file 而不是 nacos —— 理由见前面的「重要：Seata 客户端不能用 Nacos 注册中心」
    type: file
  service:
    # vgroup-mapping 的键是事务组、值是集群名；grouplist 再按集群名给地址。
    # 写成 grouplist.ticket_tx_group 是错的，会报 Failed to get available servers。
    vgroup-mapping:
      ticket_tx_group: default
    grouplist:
      default: 127.0.0.1:8091
```

- [x] **步骤 3：验证 Seata 客户端能连上 TC**

重启 user-service，观察日志：

```bash
cd /c/java/workspace/AICoding/ticket_cloud/ticket-user-service && mvn spring-boot:run
```

预期日志里出现（这一段是从实际运行中抄下来的）：

```
register success, cost 252 ms, version:2.5.0, role:TMROLE, channel: L:/127.0.0.1:53305 - R:/127.0.0.1:8091
RM will register :jdbc:mysql://127.0.0.1:3307/ticket_user
register success, cost 13 ms, version:2.5.0, role:RMROLE, channel: L:/127.0.0.1:53307 - R:/127.0.0.1:8091
```

**如果日志里完全没有 Seata 相关的行**：说明 `seata.enabled` 没生效或依赖没进来。检查：
```bash
mvn -pl ticket-user-service dependency:tree | grep -i seata
```
预期能看到 `org.apache.seata:seata-spring-boot-starter:2.5.0`。

**如果报 `Failed to get available servers`**：`grouplist` 的键和 `vgroup-mapping` 的值对不上。检查两处是不是都写的 `default`：

```yaml
service:
  vgroup-mapping:
    ticket_tx_group: default     # 值
  grouplist:
    default: 127.0.0.1:8091      # 键，必须是同一个词
```

**如果报 `no available service found in cluster 'DEFAULT'`**：说明你用的是 `registry.type: nacos`。改成 `file`——理由见前面的专节。

**如果连不上 `127.0.0.1:8091`**：确认 Seata 容器在跑且端口映射正确：
```bash
docker ps --filter name=tc-seata --format "{{.Names}} {{.Status}}"
timeout 3 bash -c 'cat < /dev/null > /dev/tcp/127.0.0.1/8091' && echo "8091 可达" || echo "8091 不可达"
```

- [x] **步骤 4：编写 ChaosProperties**

创建 `ticket-order-service/src/main/java/com/ticketcloud/order/config/ChaosProperties.java`：

```java
package com.ticketcloud.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 故障注入开关。只用于演练，生产环境绝不该出现这个类 ——
 * 它能让人为地把一笔下单打成失败，用来观察 Seata 的回滚。
 */
@ConfigurationProperties(prefix = "ticket.chaos")
public class ChaosProperties {

    /** true = 锁座成功后、冻结余额前人为抛异常，用来演示全局回滚 */
    private boolean failAfterSeatLock = false;

    public boolean isFailAfterSeatLock() { return failAfterSeatLock; }
    public void setFailAfterSeatLock(boolean failAfterSeatLock) { this.failAfterSeatLock = failAfterSeatLock; }
}
```

在 order-service 的 `application.yml` 追加：

```yaml
ticket:
  chaos:
    fail-after-seat-lock: false
```

- [x] **步骤 5：改造 OrderService**

修改 `ticket-order-service/.../service/OrderService.java`：

**① 加导入**

```java
import com.ticketcloud.order.config.ChaosProperties;
import org.apache.seata.spring.annotation.GlobalTransactional;
```

**② 构造器改成最终形态**

`orderItemMapper` 不再由 `OrderService` 持有（写入逻辑要挪到 `OrderWriter`，见 ⑥），换成一个 `OrderWriter`；同时加 `ChaosProperties`。

```java
    private final OrderMapper orderMapper;
    private final SeatClient seatClient;
    private final AccountClient accountClient;
    private final MovieClient movieClient;
    private final RedissonClient redisson;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper objectMapper;
    private final OrderProperties props;
    private final ChaosProperties chaos;
    private final OrderWriter orderWriter;

    public OrderService(OrderMapper orderMapper,
                        SeatClient seatClient,
                        AccountClient accountClient,
                        MovieClient movieClient,
                        RedissonClient redisson,
                        KafkaTemplate<String, String> kafka,
                        ObjectMapper objectMapper,
                        OrderProperties props,
                        ChaosProperties chaos,
                        OrderWriter orderWriter) {
        this.orderMapper = orderMapper;
        this.seatClient = seatClient;
        this.accountClient = accountClient;
        this.movieClient = movieClient;
        this.redisson = redisson;
        this.kafka = kafka;
        this.objectMapper = objectMapper;
        this.props = props;
        this.chaos = chaos;
        this.orderWriter = orderWriter;
    }
```

**③ `create()` 加 `@GlobalTransactional`**

```java
    /**
     * 下单。
     *
     * 【@GlobalTransactional 必须在 public 入口方法上】——
     * doCreate() 是同类内部调用，AOP 代理不生效；
     * 注解写在那里会静默失效，全局事务根本不会开启。
     *
     * 全局事务覆盖：order 库写订单 + seat 服务锁座 + user 服务冻结余额。
     * 任何一步抛异常，Seata TC 会通知三个分支用 undo_log 反向补偿。
     */
    @GlobalTransactional(name = "create-order", rollbackFor = Exception.class)
    public OrderResponse create(Long userId, CreateOrderRequest req) {
        RLock lock = redisson.getLock("order:lock:user:" + userId);
        // ...锁逻辑不变...
    }
```

**④ 删掉手动补偿**

`doCreate()` 里这段：

```java
        boolean seatsLocked = false;
        try {
            Result<Void> lockResult = seatClient.lock(...);
            ResultChecks.check(lockResult);
            seatsLocked = true;

            Result<Void> freezeResult = accountClient.freeze(...);
            ResultChecks.check(freezeResult);
        } catch (RuntimeException e) {
            compensate(order, req.getScheduleId(), req.getSeatIds(), seatsLocked);
            throw e;
        }
```

改成：

```java
        // ④ 锁座 + 冻结余额。
        // 不再需要手动补偿：这两步和上面的写订单都在同一个全局事务里，
        // 任一步失败，Seata 会通知所有分支用 undo_log 反向补偿。
        Result<Void> lockResult = seatClient.lock(
                seatBody(req.getScheduleId(), req.getSeatIds(), order.getOrderNo()));
        ResultChecks.check(lockResult);

        // 故障注入：锁座成功后人为失败，用来观察全局回滚
        if (chaos.isFailAfterSeatLock()) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "混沌演练：锁座后人为失败，观察 Seata 全局回滚");
        }

        Result<Void> freezeResult = accountClient.freeze(
                Map.of("userId", userId, "amount", total));
        ResultChecks.check(freezeResult);
```

**⑤ 删掉 `compensate()` 方法整体。**

**⑥ 把写订单拆到独立的 `OrderWriter`（这一步不能省）**

现在 `saveOrder()` 上的 `@Transactional` 是**无效的**——它是同类内部调用（`this.saveOrder(...)`），Spring 的代理不介入。在计划 3 里这没有实际危害，但在 Seata AT 模式下**会破坏正确性**：

- Seata AT 的分支事务要求「业务数据 + undo_log 在**同一个本地事务**里提交」
- 没有本地事务时，MyBatis 的每条 SQL 各自自动提交，undo_log 可能落在一个独立的提交里
- 结果：回滚时可能找不到对应的 undo_log，或者前后镜像对不上

所以必须让本地事务真正生效。做法是把写入逻辑挪到一个独立的 bean 里：

创建 `ticket-order-service/src/main/java/com/ticketcloud/order/service/OrderWriter.java`：

```java
package com.ticketcloud.order.service;

import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.entity.OrderItem;
import com.ticketcloud.order.mapper.OrderItemMapper;
import com.ticketcloud.order.mapper.OrderMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

/**
 * 订单的本地写入。
 *
 * 单独一个 bean 的唯一理由：让 @Transactional 真的生效。
 * 放在 OrderService 里就是同类内部调用，代理不会介入，注解形同虚设 ——
 * 而 Seata AT 要求「业务数据 + undo_log 同一个本地事务提交」，
 * 没有本地事务会破坏 AT 的补偿正确性。
 */
@Component
public class OrderWriter {

    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;

    public OrderWriter(OrderMapper orderMapper, OrderItemMapper orderItemMapper) {
        this.orderMapper = orderMapper;
        this.orderItemMapper = orderItemMapper;
    }

    @Transactional
    public void save(OrderEntity order, List<Long> seatIds, BigDecimal unitPrice) {
        orderMapper.insert(order);
        for (Long seatId : seatIds) {
            OrderItem item = new OrderItem();
            item.setOrderNo(order.getOrderNo());
            item.setSeatId(seatId);
            item.setPrice(unitPrice);
            orderItemMapper.insert(item);
        }
    }
}
```

然后在 `OrderService` 里：

- 删掉 `saveOrder()` 方法（`orderItemMapper` 字段在步骤 ② 已经移除）
- 把 `saveOrder(order, req.getSeatIds(), schedule.getPrice())` 改成 `orderWriter.save(...)`

**注意**：删掉 `orderItemMapper` 之后，`OrderServiceTest` 里对 `orderItemMapper` 的断言要改成对 `OrderWriter` 的验证。更简单也更清晰的做法是：在测试里继续 mock `OrderItemMapper`，但把它注入给一个**真实的** `OrderWriter`：

```java
        // setUp 里：
        OrderWriter orderWriter = new OrderWriter(orderMapper, orderItemMapper);
        orderService = new OrderService(orderMapper, seatClient, accountClient, movieClient,
                redisson, kafka, new ObjectMapper(), props, chaos, orderWriter);
```

这样 `verify(orderItemMapper, times(2)).insert(...)` 仍然有效（`OrderWriter` 是真实对象，它调用的 mapper 是 mock）。

注意：`new OrderWriter(...)` 是手工构造的，`@Transactional` 在测试里不会生效——这没关系，测试验证的是「调了几次 insert」，不是事务语义。

- [x] **步骤 6：更新测试**

`OrderServiceTest` 里这两个测试的前提已经不成立了（不再有手动补偿）：

- `create_compensates_and_rethrows_when_seat_lock_fails`
- `create_compensates_seats_and_order_when_balance_freeze_fails`

替换为：

```java
    @Test
    void create_propagates_when_seat_lock_fails_without_manual_compensation() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(
                Result.error(ResultCode.SEAT_OCCUPIED, "座位已被占用"));

        assertThrows(BusinessException.class, () -> orderService.create(1L, request()));

        // 回滚交给 Seata，这里不再手动 release/delete。
        // 这两条断言就是「补偿逻辑已移除」的证据 —— 将来如果有人把补偿加回来，测试会失败。
        verify(seatClient, never()).release(any());
        verify(orderMapper, never()).deleteById(any());
        verifyNoInteractions(kafka);
    }

    @Test
    void create_propagates_when_balance_freeze_fails() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(Result.success());
        when(accountClient.freeze(any())).thenReturn(
                Result.error(ResultCode.INSUFFICIENT_BALANCE, "余额不足"));

        assertThrows(BusinessException.class, () -> orderService.create(1L, request()));

        verify(seatClient, never()).release(any());
        verify(orderMapper, never()).deleteById(any());
        verifyNoInteractions(kafka);
    }
```

并把 `setUp()` 里的构造调用改成（注意 `orderItemMapper` 不再直接注入 `OrderService`，而是注入 `OrderWriter`）：

```java
        ChaosProperties chaos = new ChaosProperties();
        chaos.setFailAfterSeatLock(false);

        OrderWriter orderWriter = new OrderWriter(orderMapper, orderItemMapper);
        orderService = new OrderService(orderMapper, seatClient, accountClient, movieClient,
                redisson, kafka, new ObjectMapper(), props, chaos, orderWriter);
```

再加一个测试验证故障注入开关确实生效：

```java
    @Test
    void chaos_switch_throws_after_seat_lock() {
        when(orderMapper.selectCount(any())).thenReturn(0L);
        when(movieClient.getSchedule(1L)).thenReturn(Result.success(schedule()));
        when(seatClient.lock(any())).thenReturn(Result.success());

        ChaosProperties chaos = new ChaosProperties();
        chaos.setFailAfterSeatLock(true);
        OrderWriter writer = new OrderWriter(orderMapper, orderItemMapper);
        OrderService withChaos = new OrderService(orderMapper, seatClient, accountClient,
                movieClient, redisson, kafka, new ObjectMapper(),
                new OrderProperties(), chaos, writer);

        BusinessException e = assertThrows(BusinessException.class,
                () -> withChaos.create(1L, request()));
        assertTrue(e.getMessage().contains("混沌演练"));
        // 冻结余额不该被调用
        verify(accountClient, never()).freeze(any());
    }
```

运行：
```bash
cd /c/java/workspace/AICoding/ticket_cloud && mvn -pl ticket-order-service test
```
预期：PASS，**9 个测试**（原有 8 个，删掉 2 个补偿测试，换成 2 个异常传播测试，再加 1 个混沌开关测试）。

- [x] **步骤 7：验证全局回滚**

重启 user / seat / order 三个服务（order 要带上新配置）。

**先记录基线**：
```bash
# 选两个空闲座位
curl -s http://127.0.0.1:8083/api/seat/map/1 | grep -oE '"seatId":[0-9]+' | head -4
# 假设用 43、37（先确认它们当前是 0 可售）
docker exec tc-mysql mysql -uroot -proot -N -e \
  "SELECT id,status,IFNULL(order_no,'NULL') FROM ticket_seat.seat WHERE id IN (43,37);"
# 账户
curl -s http://127.0.0.1:8081/api/account/1
```

**打开故障注入**：把 order-service 的 `ticket.chaos.fail-after-seat-lock` 改成 `true`，重启。

> 更快的方式是用环境变量覆盖，不用改文件：
> ```bash
> TICKET_CHAOS_FAILAFTERSEATLOCK=true mvn spring-boot:run
> ```

**下单**（经网关，用一个还没下单的用户，避免被「未支付订单」挡住；bob 是 userId 2）：
```bash
TOKEN=$(curl -s -X POST http://127.0.0.1:8080/api/user/login \
  -H "Content-Type: application/json" -d '{"username":"bob","password":"123456"}' \
  | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')

curl -s -X POST http://127.0.0.1:8080/api/order \
  -H "Content-Type: application/json" -H "Authorization: Bearer $TOKEN" \
  -d '{"scheduleId":1,"seatIds":[43,37]}'
```
预期：`{"code":500,"message":"混沌演练：锁座后人为失败，观察 Seata 全局回滚",...}`

**等 3 秒后核对三方数据**：

```bash
# ① 订单库里不该有这笔订单（order 分支已回滚）
docker exec tc-mysql mysql -uroot -proot -N -e \
  "SELECT COUNT(*) FROM ticket_order.\`order\` WHERE user_id=2;"

# ② 座位应回到可售（seat 分支已回滚）
docker exec tc-mysql mysql -uroot -proot -N -e \
  "SELECT id,status,IFNULL(order_no,'NULL') FROM ticket_seat.seat WHERE id IN (43,37);"

# ③ 账户余额应完全没动（user 分支已回滚）
curl -s http://127.0.0.1:8081/api/account/2

# ④ undo_log 应已清空
docker exec tc-mysql mysql -uroot -proot -N -e \
  "SELECT (SELECT COUNT(*) FROM ticket_order.undo_log) AS order_undo,
          (SELECT COUNT(*) FROM ticket_seat.undo_log)  AS seat_undo,
          (SELECT COUNT(*) FROM ticket_user.undo_log)  AS user_undo;"
```

预期：① 0；② 两行都是 `status=0, order_no=NULL`；③ `balance 1000, frozen 0`；④ 三个都是 0。

**关掉故障注入**，重启 order-service。

- [x] **步骤 8：记录一个 Seata 管不到的地方**

**Redis 里的座位占位不会随全局事务回滚。** 回滚后你会看到：

```bash
docker exec tc-redis redis-cli exists "seat:occupy:1:43"
```
预期：`1`（仍存在）。

因为 Redis 不是 Seata 的事务资源。这个占位会在 TTL（15 分钟）到期后自动消失。

**这不是 bug，是边界**：Seata 只管理数据库事务，管不了 Redis。真实系统里常见的处理是：
- 接受这个窗口（座位暂时不可售，TTL 到了自动恢复）
- 或者用 TCC 模式，把「锁座」拆成 Try/Confirm/Cancel 三段，由 Seata 显式调用 Cancel

本项目选前者，并把这一点写进 `docs`。**如果你在面试里被问到「Seata 能回滚 Redis 吗」，正确答案是不能。**

- [ ] ~~**步骤 9：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-user-service/ ticket-seat-service/ ticket-order-service/
git commit -m "feat: replace manual compensation with Seata global transaction"
```

---

## 任务 2：Sentinel 接入与网关流控

**文件：**
- 修改：`ticket-gateway/pom.xml`、`ticket-gateway/src/main/resources/application.yml`
- 创建：`ticket-gateway/.../config/GatewaySentinelConfig.java`
- 修改：`ticket-movie-service/pom.xml`、`application.yml`（只为接入 Dashboard）
- 修改：`ticket-order-service/pom.xml`、`application.yml`
- 测试：`ticket-gateway/.../config/GatewaySentinelConfigTest.java`

### 网关为什么需要两个依赖

- `spring-cloud-alibaba-sentinel-gateway`：提供 `sentinel-spring-cloud-gateway-v6x-adapter` 与网关规则支持
- `spring-cloud-starter-alibaba-sentinel`：核心客户端与 `spring.cloud.sentinel.*` 配置绑定

**只加第一个不够**——它的 POM 里没有核心 starter。漏了的症状是 `spring.cloud.sentinel.*` 的配置完全不生效，且不报错。

- [x] **步骤 1：网关加依赖**

在 `ticket-gateway/pom.xml` 加：

```xml
    <dependency>
      <groupId>com.alibaba.cloud</groupId>
      <artifactId>spring-cloud-starter-alibaba-sentinel</artifactId>
    </dependency>
    <dependency>
      <groupId>com.alibaba.cloud</groupId>
      <artifactId>spring-cloud-alibaba-sentinel-gateway</artifactId>
    </dependency>
```

**⚠ 关于 `spring-boot-starter-web`**：SCA 的 sentinel starter 的 POM 里**声明了** `spring-boot-starter-web`、`spring-boot-starter-webflux`、`spring-cloud-starter-openfeign` 三个依赖，但**三个都是 `<optional>true</optional>`**——optional 依赖不传递，所以网关不会因此被拉起 Tomcat。

但**不要凭这句话就放心**。加完一定要跑一遍依赖树（见下），因为将来升级 SCA 版本时，这个 optional 标记有可能被去掉。

```bash
cd /c/java/workspace/AICoding/ticket_cloud
mvn -pl ticket-gateway dependency:tree | grep -E "spring-boot-starter-web|spring-boot-starter-webflux"
```
预期：**只有 webflux，没有 web**。若出现 `spring-boot-starter-web`，网关会以 servlet 模式启动并失败——必须先排除掉。

- [x] **步骤 2：网关加 Sentinel 配置**

`ticket-gateway/src/main/resources/application.yml` 的 `spring.cloud` 下追加：

```yaml
      sentinel:
        eager: true
        transport:
          dashboard: 127.0.0.1:8858
        scg:
          fallback:
            mode: response
            response-status: 429
            response-body: '{"code":429,"message":"请求过于频繁，请稍后再试","data":null,"success":false}'
```

**`eager: true` 很重要**：默认是懒加载，如果没有流量，控制台里看不到这个应用，会让人以为没接入成功。

- [x] **步骤 3：编写网关限流规则**

创建 `ticket-gateway/src/main/java/com/ticketcloud/gateway/config/GatewaySentinelConfig.java`：

```java
package com.ticketcloud.gateway.config;

import com.alibaba.csp.sentinel.adapter.gateway.common.SentinelGatewayConstants;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiDefinition;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiPathPredicateItem;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.ApiPredicateItem;
import com.alibaba.csp.sentinel.adapter.gateway.common.api.GatewayApiDefinitionManager;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayFlowRule;
import com.alibaba.csp.sentinel.adapter.gateway.common.rule.GatewayRuleManager;
import jakarta.annotation.PostConstruct;
import org.springframework.context.annotation.Configuration;

import java.util.HashSet;
import java.util.Set;

/**
 * 网关层限流规则。
 *
 * 这里用「API 分组」而不是给每条路由单独配规则：
 * API 分组是按路径前缀聚类的逻辑单元，规则挂在分组上，
 * 加一条路由不用改规则。生产里也是这样做的。
 *
 * 本计划先用代码写死，任务 3 会改成从 Nacos 拉取。
 */
@Configuration
public class GatewaySentinelConfig {

    public static final String API_ORDER = "api-order";
    public static final String API_PUBLIC = "api-public";

    @PostConstruct
    public void init() {
        initApiGroups();
        initFlowRules();
    }

    private void initApiGroups() {
        Set<ApiDefinition> defs = new HashSet<>();

        // 下单入口：保护最核心的写链路
        ApiDefinition order = new ApiDefinition(API_ORDER)
                .setPredicateItems(Set.of(
                        new ApiPathPredicateItem()
                                .setPattern("/api/order/**")
                                .setMatchStrategy(SentinelGatewayConstants.URL_MATCH_STRATEGY_PREFIX)));
        defs.add(order);

        // 公开查询：影片与场次
        ApiDefinition pub = new ApiDefinition(API_PUBLIC)
                .setPredicateItems(Set.of(
                        new ApiPathPredicateItem()
                                .setPattern("/api/movie/**")
                                .setMatchStrategy(SentinelGatewayConstants.URL_MATCH_STRATEGY_PREFIX),
                        new ApiPathPredicateItem()
                                .setPattern("/api/schedule/**")
                                .setMatchStrategy(SentinelGatewayConstants.URL_MATCH_STRATEGY_PREFIX)));
        defs.add(pub);

        GatewayApiDefinitionManager.loadApiDefinitions(defs);
    }

    private void initFlowRules() {
        Set<GatewayFlowRule> rules = new HashSet<>();

        // 下单：QPS 50，快速失败
        rules.add(new GatewayFlowRule(API_ORDER)
                .setResourceMode(SentinelGatewayConstants.RESOURCE_MODE_CUSTOM_API_NAME)
                .setCount(50)
                .setIntervalSec(1));

        // 公开查询：QPS 200
        rules.add(new GatewayFlowRule(API_PUBLIC)
                .setResourceMode(SentinelGatewayConstants.RESOURCE_MODE_CUSTOM_API_NAME)
                .setCount(200)
                .setIntervalSec(1));

        GatewayRuleManager.loadRules(rules);
    }
}
```

- [x] **步骤 4：给 movie / order 接入 Dashboard**

**两个服务的 pom 都要显式加**——SCA 的 seata starter 里对 sentinel 的依赖是 `optional`，不传递。第一次执行时就是因为信了「应该会传递」，导致 order 根本没接入 Sentinel，启动日志里一行 sentinel 都没有。

```xml
    <dependency>
      <groupId>com.alibaba.cloud</groupId>
      <artifactId>spring-cloud-starter-alibaba-sentinel</artifactId>
    </dependency>
```

两个服务的 `application.yml` 的 `spring.cloud` 下加：

```yaml
      sentinel:
        eager: true
        transport:
          dashboard: 127.0.0.1:8858
```

- [x] **步骤 5：重启并验证**

重启 gateway / movie / order，然后：

```bash
# 打开 Sentinel 控制台
# 浏览器访问 http://127.0.0.1:8858 ，账号密码都是 sentinel
```

预期：左侧能看到 `ticket-gateway`、`ticket-movie-service`、`ticket-order-service` 三个应用（`eager: true` 让它们不等流量就出现）。

**压一下网关，看限流是否生效**：

```bash
# 并发 300 次打下单接口（用 bob 的 token；你会看到部分 429）
TOKEN=$(curl -s -X POST http://127.0.0.1:8080/api/user/login \
  -H "Content-Type: application/json" -d '{"username":"bob","password":"123456"}' \
  | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')

for i in $(seq 1 300); do
  curl -s -o /dev/null -w "%{http_code}\n" http://127.0.0.1:8080/api/movie/list &
done | sort | uniq -c
wait
```

预期：大部分是 200，**一部分是 429**（`API_PUBLIC` 的 QPS 200 生效）。如果全是 200，把 `setCount(200)` 临时改成 `5` 再试。

- [ ] ~~**步骤 6：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-gateway/ ticket-movie-service/ ticket-order-service/
git commit -m "feat(sentinel): add gateway flow control and dashboard integration"
```

---

## 任务 3：Sentinel 热点参数、熔断与 Nacos 规则持久化

**文件：**
- 修改：`ticket-movie-service/.../service/ScheduleService.java`（`@SentinelResource`）
- 修改：`ticket-order-service/.../client/SeatClient.java`（fallbackFactory）
- 创建：`ticket-order-service/.../client/SeatClientFallbackFactory.java`
- 创建：`ticket-order-service/.../client/FallbackSupport.java`（异常归类 + 指标埋点）
- 修改：`ticket-movie-service/application.yml`、`ticket-order-service/application.yml`、`ticket-gateway/application.yml`（Nacos 数据源）
- 三个服务 pom 各加 `sentinel-datasource-nacos`
- 在 Nacos 里创建三条规则配置

### 三层防护各解决什么问题

| 层 | 规则类型 | 解决的问题 |
|---|---|---|
| 网关 | `gw-flow` | 全站入口的总闸，挡住洪峰 |
| movie 服务 | **热点参数流控** | 一部大片开票瞬间所有请求打同一个 `scheduleId`，普通 QPS 限流会连带限死其他场次 |
| order → seat | **熔断降级** | seat 服务变慢时，不要让 order 的线程被拖死 |

**熔断和限流的区别**：限流是「我主动拒绝超出能力的请求」，熔断是「下游已经不行了，我暂时不再调用它」。熔断有状态（关闭/打开/半开），限流没有。

- [x] **步骤 1：movie 服务加热点参数保护**

修改 `ticket-movie-service/.../service/ScheduleService.java`：

**① 加导入**

```java
import com.alibaba.csp.sentinel.annotation.SentinelResource;
import com.alibaba.csp.sentinel.slots.block.BlockException;
```

**② 给 `getDetail` 加注解**

```java
    /**
     * 场次详情。这是热点参数限流的落点。
     *
     * @SentinelResource 的 value 就是规则里要写的资源名。
     * blockHandler 必须签名兼容：同返回值、同参数，末尾多一个 BlockException。
     * 写成 private 不行 —— Sentinel 要通过反射调用它。
     */
    @SentinelResource(value = "scheduleDetail", blockHandler = "detailBlocked")
    public ScheduleDetail getDetail(Long scheduleId) {
        // ...原有逻辑不变...
    }

    /**
     * 被热点参数规则拦截时的降级响应。
     * 不抛异常而是返回一个「空壳」对象，让前端能展示友好提示。
     */
    public ScheduleDetail detailBlocked(Long scheduleId, BlockException ex) {
        throw new BusinessException(ResultCode.BUSINESS_ERROR,
                "该场次访问过于集中，请稍后重试");
    }
```

- [x] **步骤 2：order → seat 加熔断降级**

修改 `ticket-order-service/.../client/SeatClient.java`：

```java
@FeignClient(name = "ticket-seat-service", fallbackFactory = SeatClientFallbackFactory.class)
public interface SeatClient {
    // 方法不变
}
```

创建 `ticket-order-service/src/main/java/com/ticketcloud/order/client/SeatClientFallbackFactory.java`：

```java
package com.ticketcloud.order.client;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * seat 服务被熔断或不可达时的兜底。
 *
 * 用 FallbackFactory 而不是 fallback：只有工厂能拿到触发兜底的 Throwable，
 * 可以区分超时 / 连接失败 / 下游 5xx / Sentinel 熔断，并记录日志和指标。
 * 用 Sentinel 的 fallbackFactory 需要 feign.sentinel.enabled=true。
 */
@Component
public class SeatClientFallbackFactory implements FallbackFactory<SeatClient> {

    private static final Logger log = LoggerFactory.getLogger(SeatClientFallbackFactory.class);

    private final MeterRegistry meterRegistry;

    public SeatClientFallbackFactory(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Override
    public SeatClient create(Throwable cause) {
        // timeout / connect_refused / http_xxx / blocked_xxx
        String reason = FallbackSupport.classify(cause);

        return new SeatClient() {

            @Override
            public Result<Void> lock(Map<String, Object> body) {
                FallbackSupport.record(meterRegistry, "seat", "lock", reason);
                log.warn("seat 服务调用失败 method=lock reason={}，下单将失败并回滚", reason, cause);
                return Result.error(ResultCode.SERVICE_UNAVAILABLE, "座位服务暂时不可用，请稍后重试");
            }

            @Override
            public Result<Void> release(Map<String, Object> body) {
                FallbackSupport.record(meterRegistry, "seat", "release", reason);
                // 释放失败不能抛异常，否则会把取消订单的流程也带崩
                log.error("seat 服务调用失败 method=release reason={}，座位释放失败，将由 Redis TTL 兜底",
                        reason, cause);
                return Result.error(ResultCode.SERVICE_UNAVAILABLE, "座位服务暂时不可用，座位将在超时后自动释放");
            }
        };
    }
}
```

`FallbackSupport` 负责异常归类和指标埋点，指标为
`ticket.client.fallback{client,method,reason}`。`MovieClient`、`AccountClient`
也使用同样的工厂模式；其中 `deduct` 的兜底返回 503 后，消费者必须显式检查
返回值并抛出，否则扣款失败会被当成成功 ack。

在 order-service 的 `application.yml` 加：

```yaml
feign:
  sentinel:
    enabled: true
```

**注意这个键是 `feign.sentinel.enabled`，不是 `spring.cloud.openfeign.sentinel.enabled`**（已从配置元数据核实）。写错的话 fallback 不会生效，`@FeignClient(fallbackFactory=...)` 里的类永远不会被调用。

- [x] **步骤 3：加 Nacos 数据源依赖**

三个服务（gateway / movie / order）的 pom 各加：

```xml
    <dependency>
      <groupId>com.alibaba.csp</groupId>
      <artifactId>sentinel-datasource-nacos</artifactId>
      <version>1.8.9</version>
    </dependency>
```

**注意 groupId 是 `com.alibaba.csp`**，不是 `com.alibaba.cloud`。写在后者下面会 404。

- [x] **步骤 4：配置 Nacos 数据源**

**gateway** 的 `application.yml` 的 `spring.cloud.sentinel` 下加：

```yaml
        datasource:
          gw-flow:
            nacos:
              server-addr: 127.0.0.1:8848
              data-id: sentinel-gateway-flow-rules
              group-id: SENTINEL_GROUP
              data-type: json
              rule-type: gw-flow
          gw-api-group:
            nacos:
              server-addr: 127.0.0.1:8848
              data-id: sentinel-gateway-api-groups
              group-id: SENTINEL_GROUP
              data-type: json
              rule-type: gw-api-group
```

**movie** 的：

```yaml
        datasource:
          hot:
            nacos:
              server-addr: 127.0.0.1:8848
              data-id: sentinel-movie-hot-rules
              group-id: SENTINEL_GROUP
              data-type: json
              rule-type: param-flow
```

**order** 的：

```yaml
        datasource:
          degrade:
            nacos:
              server-addr: 127.0.0.1:8848
              data-id: sentinel-order-degrade-rules
              group-id: SENTINEL_GROUP
              data-type: json
              rule-type: degrade
```

**配了数据源之后，任务 2 里那个 `GatewaySentinelConfig.initFlowRules()` 会和 Nacos 里的规则冲突**（后加载的覆盖先加载的）。把 `initFlowRules()` 里的规则清空，只保留 API 分组定义：

```java
    private void initFlowRules() {
        // 规则改由 Nacos 下发（见 application.yml 的 sentinel.datasource）。
        // 这里故意留空 —— 如果代码里也加载规则，会和 Nacos 的规则互相覆盖，
        // 排查时会看到「控制台改了规则但很快又变回去」这种诡异现象。
        GatewayRuleManager.loadRules(Set.of());
    }
```

- [x] **步骤 5：在 Nacos 里创建规则**

用 Nacos API 发布配置（也可以用控制台 `http://127.0.0.1:8849/` 手动创建）：

```bash
TOKEN=$(curl -s -X POST "http://127.0.0.1:8848/nacos/v3/auth/user/login" \
  -d "username=nacos&password=nacos" | sed -n 's/.*"accessToken":"\([^"]*\)".*/\1/p')

# ① 网关 API 分组
curl -s -X POST "http://127.0.0.1:8848/nacos/v3/admin/cs/config" \
  -H "accessToken: $TOKEN" \
  --data-urlencode "dataId=sentinel-gateway-api-groups" \
  --data-urlencode "groupName=SENTINEL_GROUP" \
  --data-urlencode "type=json" \
  --data-urlencode 'content=[{"apiName":"api-order","predicateItems":[{"pattern":"/api/order/**","matchStrategy":2}]},{"apiName":"api-public","predicateItems":[{"pattern":"/api/movie/**","matchStrategy":2},{"pattern":"/api/schedule/**","matchStrategy":2}]}]'

# ② 网关流控规则
curl -s -X POST "http://127.0.0.1:8848/nacos/v3/admin/cs/config" \
  -H "accessToken: $TOKEN" \
  --data-urlencode "dataId=sentinel-gateway-flow-rules" \
  --data-urlencode "groupName=SENTINEL_GROUP" \
  --data-urlencode "type=json" \
  --data-urlencode 'content=[{"resource":"api-order","resourceMode":1,"grade":1,"count":50,"intervalSec":1},{"resource":"api-public","resourceMode":1,"grade":1,"count":200,"intervalSec":1}]'

# ③ movie 热点参数规则
curl -s -X POST "http://127.0.0.1:8848/nacos/v3/admin/cs/config" \
  -H "accessToken: $TOKEN" \
  --data-urlencode "dataId=sentinel-movie-hot-rules" \
  --data-urlencode "groupName=SENTINEL_GROUP" \
  --data-urlencode "type=json" \
  --data-urlencode 'content=[{"resource":"scheduleDetail","grade":1,"paramIdx":0,"count":5,"durationInSec":1}]'

# ④ order 熔断规则
curl -s -X POST "http://127.0.0.1:8848/nacos/v3/admin/cs/config" \
  -H "accessToken: $TOKEN" \
  --data-urlencode "dataId=sentinel-order-degrade-rules" \
  --data-urlencode "groupName=SENTINEL_GROUP" \
  --data-urlencode "type=json" \
  --data-urlencode 'content=[{"resource":"http://ticket-seat-service/api/seat/lock","grade":0,"count":500,"timeWindow":10,"minRequestAmount":5,"statIntervalMs":10000,"slowRatioThreshold":0.5}]'
```

**关于熔断规则里的资源名**：Sentinel 的 Feign 集成用 **URL 作为资源名**，格式是 `http://<服务名><路径>`。如果这里写错，规则不会生效——验证方式见下一步。

- [x] **步骤 6：验证规则真的从 Nacos 生效**

重启 gateway / movie / order，然后：

```bash
# ① 看日志里有没有 Nacos 数据源加载成功
#    （启动日志里会有 "NacosDataSource" 或规则加载的信息）
```

```bash
# ② 热点参数：快速打同一个场次
for i in $(seq 1 20); do
  curl -s -o /dev/null -w "%{http_code} " http://127.0.0.1:8080/api/schedule/1 &
done; wait; echo
```
预期：前几个 200，之后出现 500（`detailBlocked` 抛的业务异常）。**注意 Sententinel 的 blockHandler 抛异常时 HTTP 状态取决于全局异常处理器，这里会变成 500 而不是 429**——这是本项目用 `Result` 统一响应的代价，不影响「限流确实触发了」这个结论。

```bash
# ③ 规则持久化验证：重启 movie 服务后，规则仍在
#    在 Sentinel 控制台改一条规则 → 等 2 秒 → 去 Nacos 控制台看 dataId 的内容是否变了
```

- [ ] ~~**步骤 7：Commit**~~ 【未执行：用户 CLAUDE.md 要求不自动 commit】

```bash
cd /c/java/workspace/AICoding/ticket_cloud
git add ticket-gateway/ ticket-movie-service/ ticket-order-service/
git commit -m "feat(sentinel): add hot-param, circuit breaker and Nacos rule persistence"
```

---

## 实施记录

### 任务 1 于 2026-10-17 完成

**全局回滚实测结果**（打开 `ticket.chaos.fail-after-seat-lock` 后下单）：

```
下单响应         500「混沌演练：锁座后人为失败」
订单数           0                           ← order 分支已回滚
座位 19/13       status=0, order_no=NULL     ← seat 分支已回滚
bob 账户         1000 / 0                    ← user 分支已回滚
undo_log         0 / 0 / 0                   ← 补偿记录已清空
Redis 占位       2 个仍存在                  ← 如预测，Seata 管不到
```

**执行中解决的最大问题：Seata 客户端连不上 TC**

| 步骤 | 现象 | 判断 |
|---|---|---|
| 1 | `no available service found in cluster 'DEFAULT'` | 先怀疑 registry 配置写错 |
| 2 | Nacos 里能查到 `seata-server` 在 `SEATA_GROUP` 下 | 服务端注册没问题，问题在客户端 |
| 3 | 查依赖树：`seata-all` 编译时依赖 **nacos-client 1.4.6**，classpath 上是 **3.0.3** | **版本不兼容**。Seata 的注册中心实现按 1.x API 写，跑在 3.x 客户端上查不到实例且不抛异常 |
| 4 | 查 Seata 2.6.0 的 POM | 依然是 1.4.6，升级无效 |
| 5 | 改用 `registry.type: file` | 报 `Failed to get available servers` |
| 6 | `grouplist` 的键写成 `ticket_tx_group` | 错。键应该是**集群名**（`default`），事务组通过 `vgroup-mapping` 映射到它 |
| 7 | 改成 `vgroup-mapping.ticket_tx_group: default` + `grouplist.default: 127.0.0.1:8091` | **连通**，TM/RM 均注册成功 |

**教训**：Seata 的 Nacos 客户端版本与 SCA 的 nacos-client 存在硬冲突，这是真实的生态问题。`file` 注册中心是可行的绕行方案；如果将来要用 Nacos 注册中心，需要等 Seata 升级其 nacos-client 依赖。

**另一个修正**：写订单的本地事务从 `OrderService` 内部方法挪到了独立的 `OrderWriter` bean。原来自调用导致 `@Transactional` 不生效，在 Seata AT 下会破坏 undo_log 与业务数据的原子性。

### 任务 2 于 2026-10-17 完成（过程中改了两处设计）

**最终可用的配置**（与计划初稿不同，已按实测修正）：

| 项 | 计划初稿 | 实测修正 |
|---|---|---|
| 限流资源 | API 分组（`RESOURCE_MODE_CUSTOM_API_NAME`） | **路由级**（`RESOURCE_MODE_ROUTE_ID`，资源名 = 路由 id） |
| 规则加载时机 | `@PostConstruct` | **`ApplicationRunner`** |
| 网关组件扫描 | `scanBasePackages = "com.ticketcloud"` | **只扫本模块**（默认） |

**四个坑，按踩到的顺序：**

| # | 现象 | 根因 | 修法 |
|---|---|---|---|
| 1 | order-service 在 Dashboard 里看不到，启动日志也没有 sentinel 行 | SCA 的 seata starter 里 sentinel 依赖是 **optional**，不传递 | order 的 pom 显式加 `spring-cloud-starter-alibaba-sentinel` |
| 2 | 阈值降到 5，30 次请求仍全 200 | 先怀疑规则没加载；Dashboard API 确认规则**已加载** | 继续排查（见下） |
| 3 | 看 Sentinel 指标日志发现 `blockQps=11` —— **其实一直在拦**，只是 HTTP 返回 200 + `{"code":500}` | `ticket-common` 的 `GlobalExceptionHandler`（Servlet 的 `@RestControllerAdvice`）在 WebFlux 网关里也被当作 `@ControllerAdvice` 生效，把 `BlockException` 兜成了 500 | `GatewayApplication` 去掉 `scanBasePackages`，不扫描 `com.ticketcloud.common` |
| 4 | API 分组规则始终不匹配 | `ApiDefinition` 本身不含匹配逻辑，依赖 `GatewayApiMatcherManager` 的观察者刷新，本组合下没被触发 | 改用路由级规则 |

**一个副产品**：Gateway 的 `@PostConstruct` 加载规则会被 SCA 的 `SentinelSCGAutoConfiguration` 覆盖，所以改成 `ApplicationRunner`（容器就绪后执行）。

**教训**：「限流没生效」不一定是规则没配 —— 先看 Sentinel 的 `~/logs/csp/*-metrics.log` 里的 `blockQps`，那是最直接的证据。HTTP 状态码可能被别的层改写过。

### 任务 3 于 2026-10-17 完成：热点参数、熔断、Nacos 持久化

**最终验证结果**（三条规则全部由 Nacos 驱动）：

| 规则 | dataId | 验证 |
|---|---|---|
| 网关流控 | `sentinel-gateway-flow-rules` | movie=200 / order=50，正常流量全 200；临时改成 5 时出现 429 |
| 热点参数 | `sentinel-movie-hot-rules` | `scheduleDetail[p0] <= 5/s`，连打 10 次：5 次 OK + 5 次 BLOCKED |
| 熔断 | `sentinel-order-degrade-rules` | Dashboard 反查确认已加载：`POST:http://ticket-seat-service/api/seat/lock`，慢调用比例 >50% / RT>500ms |

**关于 Nacos 持久化，有一处我最初判断错了，必须记下来：**

第一次验证时，Nacos 里把阈值改成 5、代码里留 200，重启后生效的是 **200**。我当时的结论是「Nacos 数据源没加载」。**这个结论是错的。**

真实原因是：**Nacos 数据源在容器初始化阶段就加载了规则，而代码里的 `ApplicationRunner` 跑在它之后，`loadRules` 把 Nacos 的规则覆盖了。** 把代码里的加载删掉后，Nacos 的规则立刻生效。

教训：**同一个 Manager 有两个规则来源时，后加载的赢。** 排查这类问题要先问「还有谁在往这个 Manager 里塞规则」，而不是先怀疑数据源。

**另外两个实测确认的事实：**

1. **Feign 的资源名格式**是 `POST:http://ticket-seat-service/api/seat/lock`（带 `METHOD:` 前缀）。计划初稿写的是纯 URL，那样规则不会匹配。确认方式：调一次后在 `~/logs/csp/ticket-order-service-metrics.log` 里看资源名列。
2. **熔断降级实测**：停掉 seat-service 后下单，返回「座位服务暂时不可用，请稍后重试」，而不是超时报错——Feign 的 fallbackFactory 确实生效。

---

## 本计划的完成标志

- [x] `mvn clean install` 全绿 —— BUILD SUCCESS，全项目 **67 个单测**
- [x] 三个参与事务的服务日志里能看到 Seata RM 注册成功 —— TM/RM 均注册到 `127.0.0.1:8091`
- [x] 打开故障注入后下单失败，**订单/座位/余额三方数据全部回到下单前** —— 实测订单 0 条、座位 status=0、余额 1000/0
- [x] 三个库的 `undo_log` 在事务结束后为空 —— 0/0/0（提交清理有约 5 秒异步延迟）
- [x] Redis 里的座位占位**不会**回滚 —— 实测仍在，符合预期
- [x] Sentinel 控制台能看到 gateway / movie / order 三个应用
- [x] 压测网关能看到 429 —— 返回 `{"code":429,"message":"请求过于频繁"}`
- [x] 热点参数限流对同一个 `scheduleId` 生效 —— 5 次 OK + 5 次 BLOCKED
- [x] 规则持久化在 Nacos 里，重启应用后仍在 —— 三条规则全部由 Nacos 驱动

**当前 8 个服务仍在运行**（8080-8083、8085-8087）。停的时候按端口找 PID，**不要** `taskkill //IM java.exe`。

## 给计划 5 的输入

本计划结束后，还剩：

1. **链路追踪**：跨 8 个服务的 traceId，包括 Kafka 生产者/消费者
2. **Kafka 生产语义**：幂等消费、手动 ack、死信队列、`RReliableQueue` 延迟关单
3. **可观测栈**：ELK + Prometheus + Grafana + AlertManager
4. **演练手册**
