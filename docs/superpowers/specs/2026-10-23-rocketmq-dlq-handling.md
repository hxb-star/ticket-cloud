# RocketMQ 死信队列处理方案

> 适用对象：`ticket-order-timeout` 的消费组 `ticket-order-timeout-consumer`。
> Kafka 的 `.DLT` 主题遵循同样的原则，只是查询工具换成 Kafka 命令。

## 1. 先给结论

**这个 topic 的 DLQ 是「告警与证据」，不是「业务数据丢失」。**

订单超时关单有两条独立路径：

1. RocketMQ 定时消息：精确触发。
2. `OrderTimeoutService` 每 30 秒扫表：兜底。

消息进 DLQ 说明「精确触发连续失败」，但订单的 `expire_at` 仍在数据库里，
只要 order-service 和 MySQL 恢复，扫表最终会把订单关掉。因此：

- **不要做自动重投**。故障期间自动重投只会把同一条消息再打进 DLQ。
- **不要因为 DLQ 有消息就手工改订单状态**。先确认扫表是否已经处理。
- **必须做告警**。DLQ 为空不代表没问题（可能是扫表在兜底），
  但 DLQ 持续非空一定意味着消费者或依赖出了故障。

## 2. DLQ 是怎么产生的

```text
到点 → OrderTimeoutMessageListener.consume()
        ├─ cancel() 返回 true/false → ConsumeResult.SUCCESS → 消息结束
        └─ 抛异常 → ConsumeResult.FAILURE
                      ↓ RocketMQ 重试（10s / 30s / 1m 量级）
                      ↓ 超过 retryMaxTimes = 3
                      ↓
              %DLQ%ticket-order-timeout-consumer
```

- 终态（已支付、已取消、订单不存在）返回 `SUCCESS`，**不会**进 DLQ。
- 反序列化失败、DB 不可用、空 `orderNo` 等异常才会进 DLQ。
- `cancel()` 内部对 Feign 释放座位/解冻余额的失败是「捕获后记日志」，
  **不会**触发 RocketMQ 重试。DLQ 覆盖不到补偿动作失败；座位由 TTL 和
  `SeatReclaimService` 兜底，解冻由 order-service 的 `order_compensation`
  补偿任务自动重试（见 `2026-10-27-cancel-unfreeze-outbox-design.md`）。
- DLQ 没有自动消费者，消息会一直留在 `%DLQ%...` 里，直到过期或被处理。

## 3. 四层处理方案

### L1 发现：必须能在 5 分钟内知道

**应用侧早期信号**（已有，不需要新增依赖）：

```text
ticket_rocketmq_timeout_consume_total{result="failed"}
```

失败计数开始增长 = 正在重试，还没到 DLQ。建议加一条 Prometheus 告警：

```yaml
- alert: RocketMQTimeoutConsumeFailure
  expr: increase(ticket_rocketmq_timeout_consume_total{result="failed"}[5m]) > 0
  for: 1m
  labels:
    severity: warning
  annotations:
    summary: "订单超时消息消费失败，可能进入 DLQ"
```

**DLQ 地面真相**：一个只读检查脚本（见第 4 节）：

```bash
./scripts/dlq.sh check
```

- 有 DLQ 消息时退出码非 0，适合挂到本机 cron / CI / 手工巡检。
- `status.sh` 已经展示 DLQ topic；`dlq.sh check` 进一步给出「是否为空」的判定。

> 可选进阶：部署 rocketmq-exporter 或在 broker/proxy 打开 Prometheus 指标，
> 用 `rocketmq_dlq_*` 之类的指标直接告警。本项目 MVP 不引入新容器，
> 先用「应用失败计数 + 脚本巡检」两层。

### L2 分诊：先判断消息是否还需要处理

按顺序做，不要跳步：

```bash
# 1. 看 DLQ 有没有消息
./scripts/dlq.sh check

# 2. 按订单号定位消息
./scripts/dlq.sh show <orderNo>

# 3. 看订单真实状态
docker exec tc-mysql mysql --default-character-set=utf8mb4 -uroot -proot -e "
  SELECT order_no,status,expire_at FROM ticket_order.\`order\`
  WHERE order_no='<orderNo>';
"
```

分三种情况：

| 订单状态 | 判断 | 动作 |
|---|---|---|
| `CANCELLED` / `PAID` | 扫表或用户已经处理，DLQ 消息是**过期指令** | 归档后跳过，不重投 |
| `PENDING_PAYMENT` 且 `expire_at < now` | 扫表会在下一个 30 秒周期关闭 | 等一个扫描周期，确认关闭后归档 |
| `PENDING_PAYMENT` 且 `expire_at > now` | 定时消息提前到达或 `expire_at` 被改过 | 不重投，等真正到期 |

然后看 `order-service` 日志定位根因：

```bash
grep -a "RocketMQ 延迟关单失败" logs/ticket-order-service.json | tail -20
```

常见分类：

| 现象 | 根因 | 处置 |
|---|---|---|
| `Communications link failure` / `Connection refused` | MySQL 不可用 | 恢复 MySQL，等扫表，再决定是否重投 |
| `not-json` / `JsonParseException` | 消息体损坏或旧格式 | 修复消费者兼容性后重投 |
| `orderNo 为空` | 生产端 bug | 修复生产端；这条消息直接归档 |
| 消费线程长期占满 | DB 慢/Feign 慢 | 先扩容或恢复依赖，不要盲目重投 |
| 消息一直不到 DLQ 也不消费 | topic/消费组/Proxy 配置错 | 查 `rocketmq-client.log`，重建订阅 |

### L3 处置：人工重投

**只在同时满足以下条件时重投：**

1. 根因已经修复（DB 恢复、代码已发布）。
2. 订单仍是 `PENDING_PAYMENT` 且已过期。
3. 扫表还没处理（确认日志里没有该订单的 `超时关单`）。

重投命令：

```bash
./scripts/dlq.sh replay <orderNo>
```

实现方式：从 DLQ 按 key 查到消息体，原样重新发送到 `ticket-order-timeout`。
`OrderService.cancel()` 是条件 UPDATE，天然幂等：

- 如果订单已经被扫表关闭，消费端返回 `closed=false` 并按成功确认。
- 如果订单仍是待支付，正常关闭。
- 不会二次释放座位或二次解冻余额。

**不要批量重投**。如果 DLQ 里有大量同一原因的消息，说明故障是系统性的，
应该先修依赖/代码，再按时间顺序小批重投并观察。

### L4 归档与清理

**先归档，再清理。** 归档命令：

```bash
./scripts/dlq.sh export > dlq-$(date +%Y%m%d-%H%M).log
```

清理策略：

- **默认不清理**。`broker.conf` 的 `fileReservedTime=48` 会让消息在 48 小时后过期。
- 需要立即清理时，先确认已归档，再执行 `deleteTopic` 删除
  `%DLQ%ticket-order-timeout-consumer`。这是破坏性操作，必须人工确认。
- 不要用「重置原消费组 offset」的方式处理 DLQ —— 那只回放重试队列，
  不会处理 DLQ 里的消息。

## 4. `scripts/dlq.sh`（已实现）

一个纯 shell 脚本，不引入新服务。子命令：

| 子命令 | 行为 | 退出码 |
|---|---|---|
| `check` | 检查 `%DLQ%...` 是否存在、是否有消息 | 有消息 = 1 |
| `list` | 列出 DLQ topic 与消费进度 | 0 |
| `show <orderNo>` | 按 key 查消息并打印消息体 | 找到 = 0 |
| `replay <orderNo>` | 查消息体 → `mqadmin sendMessage` 重投 | 成功 = 0 |
| `export` | 用 `printMsg -d true` 导出全部 DLQ 消息 | 0 |

关键命令（已在本机 5.3.2 实测）：

```bash
MQA='docker exec tc-rocketmq sh /home/rocketmq/rocketmq-5.3.2/bin/mqadmin'
NS='-n rocketmq-namesrv:9876'
DLQ='%DLQ%ticket-order-timeout-consumer'

# 查消息
$MQA queryMsgByKey $NS -t "$DLQ" -k <orderNo>

# 看消息体
$MQA printMsg $NS -t "$DLQ" -d true -c UTF-8

# 重投（正常消息，DELAY topic 会立即投递；已实测可发送）
$MQA sendMessage $NS -t ticket-order-timeout -k <orderNo> -p '<body>'

# 消费进度
$MQA consumerProgress $NS -g ticket-order-timeout-consumer
```

> 注意：`mqadmin` 不在容器的 `PATH` 里，必须用绝对路径
> `/home/rocketmq/rocketmq-5.3.2/bin/mqadmin`，或 `sh ./mqadmin`（WORKDIR 是 bin）。
>
> 实测：`sendMessage` 可以向 DELAY 类型 topic 发送普通消息，消息立即投递 ——
> 这正是重投需要的语义。

## 5. 实测记录（2026-10-23）

用真实故障验证过一遍：

| 步骤 | 结果 |
|---|---|
| 消费组 `retryMaxTimes=1`，到期前停 MySQL | 监听器失败两次（21:20:21、21:21:00） |
| DLQ topic | `%DLQ%ticket-order-timeout-consumer` 自动创建 |
| 按 key 查 | `queryMsgByKey -t '%DLQ%...' -k <orderNo>` 返回消息 ID |
| 看消息体 | `{"orderNo":"...","expireAtEpochMilli":1792761590680}` |
| 重启 MySQL | 21:21:47 扫表将订单置 `CANCELLED` |
| 重投 | `sendMessage` 成功，监听器返回 `closed=false` |
| 副作用 | 座位仍为 `status=0`，余额 `1000.00 / frozen 0.00`，无二次释放 |
| Kafka 回归 | `smoke-test.sh` 全绿 |

**`consumerProgress` 的一个坑**：第一次消费失败之前，`%RETRY%<group>` 不存在，
`consumerProgress` 会报 `No topic route info ... %RETRY%...`。这不是故障；
等重试发生后再查，或者用 `topicList` / `queryMsgByKey` 判断 DLQ。

## 6. 不做什么

- 不做自动重投 / 自动补偿。DLQ 的语义就是「需要人判断」。
- 不把 DLQ 消息直接当业务事件重新广播给 Kafka。
- 不为了 DLQ 引入新的中间件或独立服务。
- 不在 `cancel()` 里把 Feign 失败改成抛异常来「让 RocketMQ 重试」——
  重试时条件 UPDATE 已经匹配 0 行，补偿动作不会被重放，只会制造误导性的 DLQ。

## 7. 落地状态

- [x] `scripts/dlq.sh`：check / list / show / replay / export
- [x] `scripts/status.sh` 调用 `dlq.sh check`
- [x] `docker/prometheus/alert-rules.yml`：`RocketMQTimeoutConsumeFailure`
- [x] Grafana 面板：`RocketMQ timeout messages`
- [x] 演练手册第 10 章「10.6 消息进入 DLQ 后怎么办」
- [ ] 可选：`dead_letter` 审计表 + 独立 DLQ 消费者（长期留存、后台页面重投）

`show` / `replay` 读取消息体的方式：`queryMsgByUniqueKey` 会把 body 写到容器内
`/tmp/rocketmq/msgbodys/<messageId>`，脚本再用 `docker exec cat` 读出来。
`replay` 默认要求输入 `YES`，批量或自动化场景才用 `--yes`。
