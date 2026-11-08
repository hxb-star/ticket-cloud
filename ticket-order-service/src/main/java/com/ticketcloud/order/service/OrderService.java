package com.ticketcloud.order.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultChecks;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.order.client.AccountClient;
import com.ticketcloud.order.client.MovieClient;
import com.ticketcloud.order.client.SeatClient;
import com.ticketcloud.order.config.ChaosProperties;
import com.ticketcloud.order.config.OrderProperties;
import com.ticketcloud.order.dto.CreateOrderRequest;
import com.ticketcloud.order.dto.OrderResponse;
import com.ticketcloud.order.dto.ScheduleDetail;
import com.ticketcloud.order.entity.OrderEntity;
import com.ticketcloud.order.mapper.OrderMapper;
import com.ticketcloud.order.messaging.OrderTimeoutPublisher;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    public static final String STATUS_PENDING = "PENDING_PAYMENT";
    /** 支付已到账、扣款未完成。重投的支付事件据此判断需要继续扣款。 */
    public static final String STATUS_PAID_UNSETTLED = "PAID_UNSETTLED";
    public static final String STATUS_PAID = "PAID";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String STATUS_REFUNDED = "REFUNDED";

    public static final String TOPIC_ORDER_CREATED = "ticket.order.created";
    public static final String TOPIC_ORDER_CANCELLED = "ticket.order.cancelled";

    private static final DateTimeFormatter ORDER_NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final TypeReference<List<Long>> LONG_LIST = new TypeReference<>() {};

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
    private final OrderTimeoutPublisher orderTimeoutPublisher;
    private final OrderCancelWriter orderCancelWriter;
    private final OrderCompensationService compensationService;
    private final MeterRegistry meterRegistry;

    public OrderService(OrderMapper orderMapper,
                        SeatClient seatClient,
                        AccountClient accountClient,
                        MovieClient movieClient,
                        RedissonClient redisson,
                        KafkaTemplate<String, String> kafka,
                        ObjectMapper objectMapper,
                        OrderProperties props,
                        ChaosProperties chaos,
                        OrderWriter orderWriter,
                        OrderTimeoutPublisher orderTimeoutPublisher,
                        OrderCancelWriter orderCancelWriter,
                        OrderCompensationService compensationService,
                        MeterRegistry meterRegistry) {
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
        this.orderTimeoutPublisher = orderTimeoutPublisher;
        this.orderCancelWriter = orderCancelWriter;
        this.compensationService = compensationService;
        this.meterRegistry = meterRegistry;
    }

    /**
     * 下单。
     *
     * 外层按 userId 加 Redisson 锁，防止同一用户并发重复下单 ——
     * 这是 check-then-act（先查有没有未支付订单、再创建），原子操作解决不了。
     *
     * 【@GlobalTransactional 必须在 public 入口方法上】——
     * doCreate() 是同类内部调用，AOP 代理不生效；注解写在那里会静默失效。
     *
     * 全局事务覆盖：order 库写订单 + seat 服务锁座 + user 服务冻结余额。
     * 任何一步抛异常，Seata TC 会通知三个分支用 undo_log 反向补偿。
     *
     * 注意 Seata 管不到 Redis：锁座在 Redis 里的占位不会随事务回滚，
     * 它会在 TTL（15 分钟）到期后自动消失。这是事务资源的边界，不是 bug。
     */
    @GlobalTransactional(name = "create-order", rollbackFor = Exception.class)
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
        orderWriter.save(order, req.getSeatIds(), schedule.getPrice());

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

        // orderNo 是 account-service 的幂等键：同一次冻结被重放时不会重复动账
        Result<Void> freezeResult = accountClient.freeze(
                Map.of("userId", userId, "amount", total, "orderNo", order.getOrderNo()));
        ResultChecks.check(freezeResult);

        // ⑤ 全部成功后才发事件。放在补偿块外面 —— 失败的单不该产生「已创建」通知
        publish(TOPIC_ORDER_CREATED, order, Map.of(
                "event", "ORDER_CREATED",
                "orderNo", order.getOrderNo(),
                "userId", userId,
                "scheduleId", req.getScheduleId(),
                "totalAmount", total));

        // ⑥ 延迟关单：RocketMQ 定时消息到点触发，定时扫表是兜底 —— 两者互补。
        // 用订单已有的 expireAt，与扫表的 expire_at 条件保持同一时间基准。
        // 投递失败不会抛出：扫表最多晚一个扫描周期关单，不应该让下单失败。
        orderTimeoutPublisher.schedule(order.getOrderNo(), order.getExpireAt());

        // 业务指标：名字用点分，Micrometer 转成 ticket_orders_placed_total。
        // ⚠ 不能叫 ticket.orders.created —— `_created` 是 Prometheus 的保留后缀
        // （OpenMetrics 用它表示「计数器创建时间」），sanitizeMetricName 会把它剥离，
        // 最终变成 ticket_orders_total，和预期不符。
        meterRegistry.counter("ticket.orders.placed").increment();

        return toResponse(order, req.getSeatIds());
    }

    /**
     * 取消订单：状态置 CANCELLED + 释放座位 + 解冻余额 + 发事件。
     *
     * 状态更新和补偿任务在 OrderCancelWriter 的同一个本地事务里提交，
     * 所以「订单已取消但不知道要解冻」的窗口不存在：
     * - 解冻立即成功 → 任务置 DONE；
     * - 解冻失败/进程崩溃 → 任务保持 PENDING，OrderCompensationService 自动重试。
     *
     * 幂等：条件 UPDATE 只对 PENDING_PAYMENT 生效，重复调用返回 false，
     * 不会重复释放座位或重复入队。
     *
     * 返回值 true 表示订单已经关闭，不表示解冻已经完成——解冻是最终一致的。
     */
    public boolean cancel(String orderNo, String reason) {
        OrderEntity order = orderMapper.selectOne(
                Wrappers.<OrderEntity>lambdaQuery().eq(OrderEntity::getOrderNo, orderNo));
        if (order == null) {
            return false;
        }
        return doCancel(order, reason);
    }

    /**
     * 用户主动取消订单：先做归属和状态校验，再走统一的取消流程。
     *
     * 校验必须在这里做：doCancel 只认 orderNo，不校验归属，
     * 把它直接暴露给 HTTP 入口会让任何登录用户都能取消别人的订单。
     * 校验通过后状态仍可能被支付/超时任务抢先改掉，那一步由条件 UPDATE 兜底，不会重复释放座位。
     */
    public void cancelByUser(Long userId, String orderNo) {
        OrderEntity order = orderMapper.selectOne(
                Wrappers.<OrderEntity>lambdaQuery().eq(OrderEntity::getOrderNo, orderNo));
        if (order == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "订单不存在");
        }
        if (!order.getUserId().equals(userId)) {
            throw new BusinessException(ResultCode.FORBIDDEN, "无权操作该订单");
        }
        if (STATUS_CANCELLED.equals(order.getStatus())) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "订单已取消");
        }
        if (!STATUS_PENDING.equals(order.getStatus())) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "订单已支付或已完成，无法取消");
        }
        if (!doCancel(order, "USER")) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "订单状态已变更，请刷新后重试");
        }
    }

    private boolean doCancel(OrderEntity order, String reason) {
        String orderNo = order.getOrderNo();

        if (!orderCancelWriter.cancelAndEnqueue(order)) {
            return false;   // 已经支付或已经取消
        }

        List<Long> seatIds = parseSeatIds(order.getSeatIds());
        try {
            // 兜底工厂会把失败转成 SERVICE_UNAVAILABLE 的 Result，所以这里必须检查返回码
            ResultChecks.check(seatClient.release(seatBody(order.getScheduleId(), seatIds, orderNo)));
        } catch (RuntimeException e) {
            log.error("取消订单时释放座位失败 orderNo={}（seat-service 的回收任务会兜底）", orderNo, e);
        }

        try {
            // 大多数情况这里一次就成功；失败时任务留在 outbox，由扫描器继续重试释放用户余额
            compensationService.execute(orderNo);
        } catch (RuntimeException e) {
            log.error("取消订单后立即解冻失败，已保留补偿任务 orderNo={}", orderNo, e);
        }

        publish(TOPIC_ORDER_CANCELLED, order, Map.of(
                "event", "ORDER_CANCELLED",
                "orderNo", orderNo,
                "userId", order.getUserId(),
                "reason", reason));

        // 带标签的计数器：按原因拆分（TIMEOUT / USER / ...）
        meterRegistry.counter("ticket.orders.cancelled", "reason", reason).increment();
        return true;
    }

    /**
     * 支付成功第一步：PENDING_PAYMENT → PAID_UNSETTLED，由 Kafka 消费者调用。
     *
     * 为什么需要中间状态：「支付到账」和「冻结转实扣」是两次不可原子化的写。
     * 原实现先把订单置成 PAID 再扣款，扣款失败后消息重投时条件 UPDATE 不匹配，
     * 消费者会把它当成重复消息 ack 掉，扣款永远不会重试，冻结余额永久悬挂。
     * 置成 PAID_UNSETTLED 后，重投的消费者能区分「已扣完」和「只置了状态」。
     *
     * 条件 UPDATE 同时承担幂等：只有 PENDING_PAYMENT 能进入中间态。
     */
    public boolean markPaidUnsettled(String orderNo, LocalDateTime paidAt) {
        int rows = orderMapper.update(null, Wrappers.<OrderEntity>lambdaUpdate()
                .set(OrderEntity::getStatus, STATUS_PAID_UNSETTLED)
                .set(OrderEntity::getPaidAt, paidAt)
                .eq(OrderEntity::getOrderNo, orderNo)
                .eq(OrderEntity::getStatus, STATUS_PENDING));
        return rows > 0;
    }

    /**
     * 支付成功第二步：扣款成功后 PAID_UNSETTLED → PAID。
     *
     * 返回 false 说明状态已被其它流程改动（订单不可能在中间态被取消，
     * 所以这属于状态异常），调用方必须抛异常，不能静默忽略。
     */
    public boolean markSettled(String orderNo) {
        int rows = orderMapper.update(null, Wrappers.<OrderEntity>lambdaUpdate()
                .set(OrderEntity::getStatus, STATUS_PAID)
                .eq(OrderEntity::getOrderNo, orderNo)
                .eq(OrderEntity::getStatus, STATUS_PAID_UNSETTLED));
        return rows > 0;
    }

    /** 内部用：查询订单当前状态，订单不存在返回 null。 */
    public String findStatus(String orderNo) {
        OrderEntity order = orderMapper.selectOne(
                Wrappers.<OrderEntity>lambdaQuery()
                        .select(OrderEntity::getStatus)
                        .eq(OrderEntity::getOrderNo, orderNo));
        return order == null ? null : order.getStatus();
    }

    /**
     * 批量查询订单状态，供 seat-service 的座位回收任务内部调用。
     *
     * 只返回 orderNo → status，不返回用户信息，避免内部接口变成越权查询入口。
     */
    public Map<String, String> findStatuses(List<String> orderNos) {
        if (orderNos == null || orderNos.isEmpty()) {
            return Map.of();
        }
        List<OrderEntity> rows = orderMapper.selectStatuses(orderNos);
        return rows.stream().collect(Collectors.toMap(
                OrderEntity::getOrderNo, OrderEntity::getStatus));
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
            return objectMapper.writeValueAsString(ids);
        } catch (Exception e) {
            throw new BusinessException(ResultCode.SYSTEM_ERROR, "座位序列化失败");
        }
    }

    private List<Long> parseSeatIds(String json) {
        try {
            return objectMapper.readValue(json, LONG_LIST);
        } catch (Exception e) {
            return List.of();
        }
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
