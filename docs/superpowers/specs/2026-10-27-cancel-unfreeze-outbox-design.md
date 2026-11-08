# 取消订单解冻失败的自动收敛：冻结流水 + 事务性 outbox

> 日期：2026-10-27
> 状态：已实现（2026-10-27）
> 影响服务：ticket-user-service、ticket-order-service
> 影响数据库：ticket_user、ticket_order

## 1. 背景

`OrderService.cancel()` 目前的执行顺序是：

```text
条件 UPDATE 订单 PENDING_PAYMENT → CANCELLED（已提交）
  → 释放座位（Redis，失败有 SeatReclaimService 兜底）
  → 解冻余额（HTTP，失败只记日志）
```

订单状态在调用两个补偿动作之前就已经提交。解冻失败时：

- 订单已经是 `CANCELLED`，order 库里没有任何「这笔单还没解冻」的记录；
- `account` 表只有汇总的 `frozen_balance`，没有「哪一笔钱属于哪个订单」；
- `POST /api/account/unfreeze` 只接收 `userId + amount`，没有幂等键，盲目重试可能把这笔钱重复解冻，甚至解冻掉同一用户其它订单的冻结余额。

座位之所以能自动恢复，是因为 `seat` 表自身记录了 `order_no` 和 `lock_expire_at`，`SeatReclaimService` 可以按订单状态收敛。余额缺少等价物，所以当前只能人工对账——而且因为缺少冻结流水，人工对账本身也缺少精确依据。

## 2. 目标与非目标

### 目标

1. 解冻失败不再依赖人工对账：取消订单时写入可重试的补偿任务，后台自动收敛。
2. `freeze / unfreeze / deduct` 全部以 `orderNo` 为幂等键，重复调用不会重复动账。
3. 每一笔订单的冻结、实扣、解冻都有可查询的流水，人工对账有依据。
4. 补偿失败必须有指标和告警，不能静默丢失。

### 非目标

1. 座位释放不纳入 outbox——`SeatReclaimService` 已经覆盖，避免重复机制。
2. 不处理「支付成功时订单已取消」的竞态——钱在外部渠道已收，仍需退款/DLT 人工处理。
3. 不改造退款流程；`REFUNDED` 状态如果需要资金流转变换，后续单独设计。
4. 不删除 `deduction` 表和对应 Java 类；它们保留为历史归档。
5. 不为升级前已经 `CANCELLED` 但解冻失败的历史订单做自动修复（无流水可依据）。

## 3. 核心决策

| 决策 | 选择 | 理由 |
|---|---|---|
| 流水模型 | 新建 `fund_record`，一个订单一行，状态 `FROZEN → DEDUCTED / RELEASED` | 一个事实源，幂等键和审计依据合一 |
| 旧 `deduction` 表 | 保留、只读、不再写入 | 避免破坏性删除；历史数据可追 |
| 补偿任务位置 | order-service 的事务性 outbox | 失败点、重试状态和订单状态在同一个库，user-service 不反向依赖 order-service |
| 补偿失败策略 | 指数退避 + 永不自动放弃 + 告警 | 资金补偿不能静默丢；永久冲突由人工处理 |
| 取消方法事务边界 | `cancel()` 不加 `@Transactional`，事务写入放到独立 bean | 不能在跨服务远程调用期间持有数据库事务/行锁 |
| 座位释放 | 保持现状 | Redis 操作本来就不随数据库事务回滚，已有兜底任务 |

## 4. 数据模型

### 4.1 ticket_user.fund_record

```sql
CREATE TABLE IF NOT EXISTS fund_record (
  id         BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no   VARCHAR(32)   NOT NULL,
  user_id    BIGINT        NOT NULL,
  amount     DECIMAL(12,2) NOT NULL,
  status     VARCHAR(16)   NOT NULL COMMENT 'FROZEN/DEDUCTED/RELEASED',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_fund_order_no (order_no),
  KEY idx_fund_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='资金流水（冻结/实扣/解冻）';
```

状态语义：

- `FROZEN`：已冻结，等待支付成功扣款或取消解冻。
- `DEDUCTED`：已冻结转实扣，终态。
- `RELEASED`：已解冻退回可用余额，终态。

一笔订单在任意时刻最多只有一个非终态。`order_no` 唯一索引同时承担幂等键。

### 4.2 ticket_order.order_compensation

```sql
CREATE TABLE IF NOT EXISTS order_compensation (
  id            BIGINT PRIMARY KEY AUTO_INCREMENT,
  order_no      VARCHAR(32)   NOT NULL,
  type          VARCHAR(24)   NOT NULL COMMENT 'UNFREEZE',
  user_id       BIGINT        NOT NULL COMMENT '取消时快照',
  amount        DECIMAL(12,2) NOT NULL COMMENT '取消时快照',
  status        VARCHAR(16)   NOT NULL COMMENT 'PENDING/DONE',
  attempts      INT           NOT NULL DEFAULT 0,
  next_retry_at DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  last_error    VARCHAR(512),
  created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_comp_order_type (order_no, type),
  KEY idx_comp_status_next (status, next_retry_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='取消订单的补偿任务（事务性 outbox）';
```

设计说明：

- `user_id` / `amount` 在取消时快照，扫描器不依赖订单表，也避免订单数据后续被改动影响补偿金额。
- `status` 只有 `PENDING` / `DONE`。失败不进入终态，持续退避重试；是否「永久失败」由告警和人工判断，不由代码猜。
- `type` 目前只有 `UNFREEZE`，保留字段为后续补偿类型留空间（例如座位释放）。
- `uk_comp_order_type` 防止同一订单同一补偿类型重复入队。

## 5. ticket-user-service 改造

### 5.1 新增组件

- `entity/FundRecord.java`：对应 `fund_record`，字段 `id/orderNo/userId/amount/status/createdAt/updatedAt`。
- `mapper/FundRecordMapper.java`：
  - `insert`（继承 `BaseMapper`）
  - `selectByOrderNo(orderNo)`：自定义 `@Select`，避免纯 Mockito 单测里的 lambda cache 问题
  - `markDeducted(orderNo, userId, amount)`：条件 UPDATE `FROZEN → DEDUCTED`
  - `markReleased(orderNo, userId, amount)`：条件 UPDATE `FROZEN → RELEASED`
- `mapper/DeductionMapper.java` 与 `entity/Deduction.java` 保留，标注为历史归档，不再被 `AccountService` 注入。

### 5.2 状态机与幂等语义

三个方法全部改为 `@Transactional`：流水状态和余额变动必须在同一个本地事务里提交或回滚。

#### freeze(userId, amount, orderNo)

```text
try
  insert fund_record(orderNo, userId, amount, FROZEN)
catch DuplicateKeyException
  rec = selectByOrderNo(orderNo)
  rec 不存在                    → 抛 SYSTEM_ERROR
  userId / amount 不一致        → 抛 BUSINESS_ERROR
  status != FROZEN              → 抛 BUSINESS_ERROR（资金流水状态异常）
  否则                          → 幂等成功，返回
rows = accountMapper.freeze(userId, amount)
rows == 0 → 抛 INSUFFICIENT_BALANCE（事务回滚，刚插入的流水一并撤销）
```

先插流水、后动余额：唯一键冲突是「这次冻结是否已经发生过」的唯一可靠判据。余额不足导致的事务回滚会同时撤销流水，不会留下「有流水没冻结」的脏数据。

#### deductFrozen(userId, amount, orderNo)

```text
rows = markDeducted(orderNo, userId, amount)
rows == 0
  rec = selectByOrderNo(orderNo)
  rec 不存在                    → 抛 BUSINESS_ERROR（流水缺失）
  userId / amount 不一致        → 抛 BUSINESS_ERROR
  status == DEDUCTED            → 幂等成功，返回
  status == RELEASED            → 抛 BUSINESS_ERROR（订单已取消，不能扣款）
  其它                          → 抛 SYSTEM_ERROR
rows = accountMapper.deductFrozen(userId, amount)
rows == 0 → 抛 BUSINESS_ERROR（事务回滚，流水状态回到 FROZEN）
```

#### unfreeze(userId, amount, orderNo)

```text
rows = markReleased(orderNo, userId, amount)
rows == 0
  rec = selectByOrderNo(orderNo)
  rec 不存在                    → 抛 BUSINESS_ERROR（流水缺失）
  userId / amount 不一致        → 抛 BUSINESS_ERROR
  status == RELEASED            → 幂等成功，返回
  status == DEDUCTED            → 抛 BUSINESS_ERROR（订单已实扣，不能解冻）
  其它                          → 抛 SYSTEM_ERROR
rows = accountMapper.unfreeze(userId, amount)
rows == 0 → 抛 BUSINESS_ERROR（事务回滚，流水状态回到 FROZEN）
```

关键点：`markReleased` 的条件里带上 `user_id` 和 `amount`。一笔错误的「同订单号、不同金额」调用不会命中 UPDATE，随后被一致性校验拒绝，而不是被当成幂等成功放过去。

### 5.3 接口与 DTO

- `AmountRequest` 增加 `@NotBlank @Size(max=32) String orderNo`，`freeze` 和 `unfreeze` 共用。
- `AccountController` 把 `orderNo` 传给 service；`deduct` 接口不变。
- `DeductRequest` 的类注释「只有扣款需要幂等键」需要改为「三个资金操作都以 orderNo 为幂等键」。
- `AccountService` 构造函数改为注入 `AccountMapper + FundRecordMapper`，移除 `DeductionMapper`。
- `AccountService` 顶部「freeze/unfreeze 不标 @Transactional」的注释更新为当前事实。

### 5.4 错误语义

不新增 `ResultCode`。状态冲突使用 `BUSINESS_ERROR`，流水缺失/并发异常使用 `SYSTEM_ERROR`，余额不足保持 `INSUFFICIENT_BALANCE`。

补偿扫描器不对错误码做「可重试/不可重试」分类：所有失败都退避重试，超过阈值只告警。永久冲突会以封顶间隔持续重试并告警，等人工处理；这比用错误码猜测终态更安全。

## 6. ticket-order-service 改造

### 6.1 下单调用变更

`doCreate()` 中的冻结调用增加 `orderNo`：

```java
accountClient.freeze(Map.of(
        "userId", userId,
        "amount", total,
        "orderNo", order.getOrderNo()));
```

`AccountClient` 的方法签名保持 `Map<String, Object>`，与现有 Feign 风格一致。`AccountClientFallbackFactory` 的 `unfreeze` 注释从「需要人工对账」改为「留待补偿任务重试」。

`@GlobalTransactional` 不变：`fund_record` 的插入和余额变动都在 user-service 的本地事务里，Seata AT 会通过 `undo_log` 一起回滚。

### 6.2 取消流程

新增 `OrderCancelWriter`（独立 `@Component`，理由同 `OrderWriter`：让 `@Transactional` 代理生效）：

```java
@Transactional
public boolean cancelAndEnqueue(OrderEntity order) {
    // 自定义 SQL，不用 lambdaUpdate().set(...)：后者在纯 Mockito 单测里
    // 会立即解析 lambda 列名并抛 "can not find lambda cache"。
    int rows = orderMapper.markCancelled(order.getOrderNo());
    if (rows == 0) {
        return false;
    }
    OrderCompensation task = new OrderCompensation();
    task.setOrderNo(order.getOrderNo());
    task.setType("UNFREEZE");
    task.setUserId(order.getUserId());
    task.setAmount(order.getTotalAmount());
    task.setStatus("PENDING");
    task.setAttempts(0);
    task.setNextRetryAt(LocalDateTime.now());
    compensationMapper.insert(task);
    return true;
}
```

条件 UPDATE 和 outbox 插入在同一个本地事务里，保证：

- 订单变为 `CANCELLED` 就一定有补偿任务；
- 重复取消时条件 UPDATE 返回 0，不会重复入队；
- outbox 插入失败时订单状态回滚，下一轮扫表/消息会重新尝试取消。

`OrderService.cancel()` 保持非事务，流程改为：

```text
selectOne(orderNo)，不存在 → false
cancelWriter.cancelAndEnqueue(order) == false → false
释放座位（try/catch，失败交给 SeatReclaimService）
compensationService.execute(orderNo)（try/catch，失败保留 PENDING）
发布 ORDER_CANCELLED 事件、打取消指标
return true
```

返回值语义不变：`true` 表示本次调用成功把订单关闭，不表示解冻已经完成。订单已经 `CANCELLED`，解冻由补偿任务负责，所以不能因为解冻失败而让调用方重试取消。

### 6.3 补偿扫描器

新增 `OrderCompensationService`（`@Component`，`@Scheduled`，与 `OrderTimeoutService` / `SeatReclaimService` 同风格）：

```text
@Scheduled(fixedDelayString = "${ticket.order.compensation.scan-interval-ms:10000}")
scan():
  tasks = compensationMapper.selectDue(now, batchSize)
  for task in tasks:
      try executeOne(task)
      catch RuntimeException → 记录日志，继续下一条
  updatePendingAgeGauge()

execute(orderNo):                       // 取消后的内联尝试
  task = compensationMapper.selectPending(orderNo, "UNFREEZE")
  if task != null → executeOne(task)

executeOne(task):
  try:
      ResultChecks.check(accountClient.unfreeze(Map.of(
              "userId", task.userId,
              "amount", task.amount,
              "orderNo", task.orderNo)))
      compensationMapper.markDone(task.id)
      counter("success")
  catch RuntimeException e:
      attempts = task.attempts + 1
      delay = min(initialBackoff * 2^(attempts-1), maxBackoff)
      compensationMapper.reschedule(task.id, attempts, now + delay, truncate(e.getMessage()))
      counter("retry")
      if attempts >= alertAfterAttempts → ERROR 日志（告警由 Prometheus 规则兜底）
```

`OrderCompensationMapper` 使用自定义 SQL，便于纯 Mockito 单测：

- `selectDue(now, limit)`：`status='PENDING' AND next_retry_at <= #{now} ORDER BY next_retry_at LIMIT #{limit}`
- `selectPending(orderNo, type)`：取一条 `PENDING`
- `markDone(id)`：`status='DONE' WHERE id=? AND status='PENDING'`
- `reschedule(id, attempts, nextRetryAt, lastError)`：更新重试元数据
- `selectOldestPendingCreatedAt()`：用于 pending age 指标

### 6.4 并发与幂等

- 扫描器和取消后的内联尝试可能同时处理同一任务。`unfreeze` 以 `fund_record` 的条件更新为唯一裁决，只有一个调用能把 `FROZEN` 改成 `RELEASED`，另一个拿到 `RELEASED` 后按幂等成功返回。不需要 `PROCESSING` 锁或分布式锁。
- 解冻成功但 `markDone` 失败：任务保持 `PENDING`，下一轮重试会再次调用 `unfreeze`；流水已是 `RELEASED`，幂等成功后再 `markDone`。
- 多实例部署下同样安全，原因同上。

### 6.5 退避与告警

- 默认：首次重试 10s 后，之后 20s、40s、80s、160s、320s，封顶 600s。
- 不自动把任务置为失败/删除。永久冲突会持续以 10 分钟间隔重试。
- `attempts` 达到 `alert-after-attempts` 时输出 ERROR 日志。
- `ticket.order.compensation.pending.age.seconds` gauge 在每轮扫描后更新：取最老的 `PENDING` 任务距现在的秒数，没有任务则为 0。

### 6.6 配置

新增 `config/OrderCompensationProperties.java`，`@ConfigurationProperties(prefix = "ticket.order.compensation")`，默认值写在字段上：

```yaml
ticket:
  order:
    compensation:
      scan-interval-ms: 10000
      batch-size: 100
      initial-backoff-seconds: 10
      max-backoff-seconds: 600
      alert-after-attempts: 8
```

`OrderServiceApplication` 已有 `@ConfigurationPropertiesScan("com.ticketcloud.order.config")`，新类放在 `com.ticketcloud.order.config` 下即可生效。

## 7. 迁移与兼容

### 7.1 新库

- `docker/init-sql/02-ticket-user.sql` 增加 `fund_record` DDL。
- `docker/init-sql/05-ticket-order.sql` 增加 `order_compensation` DDL。
- 不修改 `deduction` 表定义。

### 7.2 已有库

新增幂等迁移脚本（放在 `docker/init-sql/08-fund-record-migration.sql`，同时作为已有库的手工执行脚本）。
脚本自带 `CREATE TABLE IF NOT EXISTS`，已有库可以单独执行，不依赖先手工建表：

```sql
SET NAMES utf8mb4;
USE ticket_user;

-- 1) 历史实扣流水 → DEDUCTED
INSERT IGNORE INTO fund_record (order_no, user_id, amount, status, created_at)
SELECT order_no, user_id, amount, 'DEDUCTED', created_at
FROM deduction;

-- 2) 升级时仍未结算的订单 → FROZEN
--    PENDING_PAYMENT：等待支付或取消
--    PAID_UNSETTLED：钱已到账，扣款还没完成，后续 deduct 会迁移到 DEDUCTED
INSERT IGNORE INTO fund_record (order_no, user_id, amount, status, created_at)
SELECT order_no, user_id, total_amount, 'FROZEN', created_at
FROM ticket_order.`order`
WHERE status IN ('PENDING_PAYMENT', 'PAID_UNSETTLED');
```

执行顺序很重要：先导 `DEDUCTED`，再导 `FROZEN`，`INSERT IGNORE` 保证同一订单不会被降级成 `FROZEN`。

部署顺序（本地单实例）：

1. 停止 order-service（避免升级期间继续创建无流水的新订单）。
2. 在 MySQL 上执行迁移脚本。
3. 启动 user-service（新接口要求 `orderNo`）。
4. 启动 order-service。

`ticket` 账号对 `ticket_user` 和 `ticket_order` 都有权限（`01-init-databases.sql`），跨库 `INSERT ... SELECT` 可用。

### 7.3 兼容边界

- 升级前已经 `CANCELLED`、但当时解冻失败的订单：没有流水、没有 outbox 任务，不会被自动修复。需要人工按订单号检查账户并处理。这是本设计唯一保留的历史人工场景。
- 升级前的 `PAID` / `COMPLETED` 订单：由 `deduction` 回填为 `DEDUCTED`，可正常查询。
- `deduction` 表不再写入，查询对账应改用 `fund_record`。`Deduction` / `DeductionMapper` 保留并标注 `@Deprecated`，不删除。

## 8. 可观测性

- 计数器：`ticket.order.compensation{result=success|retry}`，Micrometer 输出为 `ticket_order_compensation_total`。
- Gauge：`ticket.order.compensation.pending.age.seconds`，输出为 `ticket_order_compensation_pending_age_seconds`。
- 日志：
  - 解冻重试：WARN，带 `orderNo / attempts / nextRetryAt / error`。
  - 超过告警阈值：ERROR。
  - 不再出现「需要人工对账」的常规日志；该措辞只保留在真正的状态冲突上。
- `docker/prometheus/alert-rules.yml` 增加：

```yaml
      - alert: OrderCompensationStuck
        # 取消订单的解冻补偿积压超过 30 分钟。
        # 常见原因：user-service 长时间不可用，或 fund_record 状态冲突（需要人工看）。
        expr: ticket_order_compensation_pending_age_seconds > 1800
        for: 5m
        labels:
          severity: warning
        annotations:
          summary: "订单解冻补偿任务积压超过 30 分钟"
          description: "最老的 PENDING 补偿任务已等待 {{ $value }} 秒；检查 order-service 日志与 order_compensation 表"
```

## 9. 测试

### 9.1 ticket-user-service

`AccountServiceTest` 重写，mock `AccountMapper + FundRecordMapper`：

- `freeze` 余额不足 → 抛 `INSUFFICIENT_BALANCE`，且不返回成功。
- `freeze` 成功 → 先插流水再动余额（`InOrder` 验证）。
- `freeze` 唯一键冲突 + 同用户同金额 + `FROZEN` → 幂等成功，不再动余额。
- `freeze` 唯一键冲突 + 金额不一致 / 状态 `DEDUCTED`/`RELEASED` → 抛异常。
- `deductFrozen` 条件更新成功 → 调 `deductFrozen`。
- `deductFrozen` 条件更新 0 行 + `DEDUCTED` → 幂等成功。
- `deductFrozen` 条件更新 0 行 + `RELEASED` → 抛异常。
- `unfreeze` 条件更新成功 → 调 `unfreeze`。
- `unfreeze` 条件更新 0 行 + `RELEASED` → 幂等成功。
- `unfreeze` 条件更新 0 行 + `DEDUCTED`/流水缺失 → 抛异常。
- 金额守恒：freeze + unfreeze 后余额与冻结余额回到原值。
- 余额更新返回 0 时，流水状态变更必须依赖事务回滚（单元测试验证抛异常，集成/手工验证回滚）。

### 9.2 ticket-order-service

`OrderServiceTest`：

- 构造函数增加 `OrderCancelWriter`、`OrderCompensationService` 依赖。
- `cancel` 订单不存在 → 返回 false，不调用 writer。
- `cancelAndEnqueue` 返回 false（条件更新 0 行）→ 返回 false，不释放座位、不入队。
- `cancelAndEnqueue` 返回 true → 释放座位、调用 `compensationService.execute`、发事件、返回 true。
- `compensationService.execute` 抛异常 → `cancel` 仍返回 true（订单已关闭）。

新增 `OrderCompensationServiceTest`：

- 解冻成功 → `markDone`。
- 解冻失败 → `reschedule`，`attempts+1`，`next_retry_at` 按退避递增。
- 同一任务重复执行 → 第二次由 user-service 幂等返回成功，仍 `markDone`。
- 单条任务异常不影响同批其它任务。
- `execute(orderNo)` 找不到 PENDING 任务 → 不做任何事。

新增 `OrderCancelWriterTest`（或并入集成测试）：

- 状态更新 0 行 → 不插 outbox。
- 状态更新 1 行 → 插入一条 `UNFREEZE/PENDING` 任务，金额和用户来自订单快照。

### 9.3 手工验证

1. 停掉 user-service，取消一笔待支付订单：
   - 订单变 `CANCELLED`；
   - `order_compensation` 出现 `PENDING` 任务；
   - `fund_record` 仍为 `FROZEN`；
   - `cancel()` 返回成功。
2. 启动 user-service，等待一个扫描周期：
   - 任务变 `DONE`；
   - `fund_record` 变 `RELEASED`；
   - 账户可用余额恢复、冻结余额减少。
3. 重复投递同一条超时关单消息 / 重复调用取消：
   - 订单条件更新返回 0，不会产生第二条补偿任务；
   - 即使任务被重放，`unfreeze` 也返回幂等成功。
4. 人为把 `fund_record.status` 改成 `DEDUCTED` 再触发补偿：
   - 任务持续 `PENDING`、`attempts` 增长；
   - `pending.age` 指标超过阈值后触发 Prometheus 告警。
5. 下单成功、支付成功：
   - `fund_record` 从 `FROZEN` 变 `DEDUCTED`；
   - 账户金额只扣一次。

## 10. 需要同步修改的代码与文档

### 代码

- ticket-user-service
  - 新增 `entity/FundRecord.java`
  - 新增 `mapper/FundRecordMapper.java`
  - 修改 `service/AccountService.java`
  - 修改 `dto/AmountRequest.java`
  - 修改 `dto/DeductRequest.java`（仅注释）
  - 修改 `controller/AccountController.java`
  - `entity/Deduction.java`、`mapper/DeductionMapper.java` 标注历史归档
  - 修改 `AccountServiceTest`
- ticket-order-service
  - 新增 `entity/OrderCompensation.java`
  - 新增 `mapper/OrderCompensationMapper.java`
  - 新增 `service/OrderCancelWriter.java`
  - 新增 `service/OrderCompensationService.java`
  - 新增 `config/OrderCompensationProperties.java`
  - 修改 `service/OrderService.java`
  - 修改 `mapper/OrderMapper.java`（新增 `markCancelled` 条件 UPDATE）
  - 修改 `client/AccountClientFallbackFactory.java`（仅注释/日志措辞）
  - 修改 `OrderServiceTest`，新增 `OrderCompensationServiceTest`
  - `application.yml` 增加 `ticket.order.compensation.*`

### SQL

- `docker/init-sql/02-ticket-user.sql`
- `docker/init-sql/05-ticket-order.sql`
- 新增 `docker/init-sql/08-fund-record-migration.sql`

### 文档与告警

- `docker/prometheus/alert-rules.yml`
- `docs/superpowers/specs/2026-10-23-rocketmq-dlq-handling.md` 第 2 节：删掉「补偿动作失败仍靠人工对账」的表述，改为 outbox 覆盖。
- `docs/演练手册.md`：增加「停 user-service → 取消订单 → 恢复后自动解冻」的演练步骤。
- `OrderService.cancel()`、`AccountService`、`AccountClientFallbackFactory` 中过时的「人工对账」注释。

## 11. 剩余人工场景

1. 升级前已经取消但解冻失败的历史订单（无流水，见 7.3）。
2. `fund_record` 与 `account.frozen_balance` 真实不一致（例如人工改库）：补偿会持续告警，需要人工核对。
3. 支付成功事件到达时订单已 `CANCELLED` / 不存在：外部渠道的钱已收，仍需退款或人工处理（`PaymentSucceededConsumer` 的 DLT 分支，不变）。

## 12. 风险与取舍

- **多一次写**：每笔订单多一次 `fund_record` 插入，每次取消多一条 outbox 记录；相对资金正确性可以接受。
- **outbox 永久重试**：永久冲突不会自动消失，会持续告警。这是有意为之——资金补偿不能静默放弃。
- **取消延迟**：`cancel()` 内联尝试解冻仍可能等待 Feign 超时，与现状一致；真正的可靠性由 outbox 提供，而不是靠这次内联调用。
- **旧表共存**：`deduction` 保留会造成两个资金表并存，但只有一个在写。对账口径必须明确写进文档：新数据查 `fund_record`，历史实扣查 `deduction`。
- **跨库迁移**：回填依赖同一 MySQL 实例和账号权限；若将来拆分实例，需要改成导出/导入或应用层回填。
