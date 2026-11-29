package com.ticketcloud.order.service;

import com.ticketcloud.common.result.ResultChecks;
import com.ticketcloud.order.client.AccountClient;
import com.ticketcloud.order.config.OrderCompensationProperties;
import com.ticketcloud.order.entity.OrderCompensation;
import com.ticketcloud.order.mapper.OrderCompensationMapper;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 取消订单的资金补偿扫描器。
 *
 * 订单链路已改为纯微信支付，取消不再冻结/解冻余额，也不再产生新的补偿任务。
 * 保留这个扫描器是为了收敛升级前遗留的 PENDING 解冻任务：存量冻结资金
 * 仍然需要退回，不能因为改版就把已冻结的余额永久悬挂。
 *
 * 设计要点：
 * - 失败不自动放弃。资金补偿不能静默丢，永久冲突会持续退避重试并告警，
 *   等人工判断；这与「重试几次就标失败」的普通任务不同。
 * - 并发安全不靠锁：user-service 的 unfreeze 以 fund_record 条件更新为
 *   唯一裁决，扫描器和取消后的内联尝试同时执行也只会有一次动账。
 * - 单条任务失败不能影响同批其它任务。
 */
@Component
public class OrderCompensationService {

    private static final Logger log = LoggerFactory.getLogger(OrderCompensationService.class);

    private static final int LAST_ERROR_MAX_LENGTH = 512;

    private final OrderCompensationMapper compensationMapper;
    private final AccountClient accountClient;
    private final OrderCompensationProperties props;
    private final MeterRegistry meterRegistry;

    /** 最老的 PENDING 任务已等待的秒数，供 Prometheus 告警使用。 */
    private final AtomicLong pendingAgeSeconds = new AtomicLong();

    public OrderCompensationService(OrderCompensationMapper compensationMapper,
                                    AccountClient accountClient,
                                    OrderCompensationProperties props,
                                    MeterRegistry meterRegistry) {
        this.compensationMapper = compensationMapper;
        this.accountClient = accountClient;
        this.props = props;
        this.meterRegistry = meterRegistry;
        Gauge.builder("ticket.order.compensation.pending.age.seconds",
                        pendingAgeSeconds, AtomicLong::doubleValue)
                .description("最老的 PENDING 补偿任务已等待的秒数")
                .register(meterRegistry);
    }

    /**
     * 取消订单后的内联尝试：大部分情况下这里就成功了，扫描器只是兜底。
     * 找不到 PENDING 任务说明已经被处理或没有需要补偿的内容，直接返回。
     */
    public void execute(String orderNo) {
        OrderCompensation task = compensationMapper.selectPending(
                orderNo, OrderCompensation.TYPE_UNFREEZE);
        if (task != null) {
            executeOne(task);
        }
    }

    /**
     * 用 fixedDelayString 而不是 fixedRate：上一轮扫完再等固定间隔，
     * 避免任务量大时扫描线程首尾相接。
     */
    @Scheduled(fixedDelayString = "${ticket.order.compensation.scan-interval-ms:10000}")
    public void scan() {
        List<OrderCompensation> tasks;
        try {
            int limit = Math.max(1, props.getBatchSize());
            tasks = compensationMapper.selectDue(LocalDateTime.now(), limit);
        } catch (RuntimeException e) {
            log.error("查询待处理补偿任务失败", e);
            return;
        }
        if (tasks == null || tasks.isEmpty()) {
            refreshPendingAge();
            return;
        }

        for (OrderCompensation task : tasks) {
            try {
                executeOne(task);
            } catch (RuntimeException e) {
                // 单条任务异常不能影响同批其它任务
                log.error("补偿任务处理异常 orderNo={} taskId={}",
                        task.getOrderNo(), task.getId(), e);
            }
        }
        refreshPendingAge();
    }

    /**
     * 执行一次解冻。所有异常都在这里消化：
     * - 成功：置 DONE；
     * - 失败：attempts + 1，按指数退避安排下一次重试，任务保持 PENDING。
     *
     * 即使 unfreeze 已经成功、markDone 失败，下一轮重试也会因流水已是
     * RELEASED 而幂等成功，不会重复加钱。
     */
    void executeOne(OrderCompensation task) {
        if (!OrderCompensation.TYPE_UNFREEZE.equals(task.getType())) {
            // 目前只有 UNFREEZE。将来新增补偿类型时，必须先在这里实现对应动作，
            // 不能让它被默认当成解冻处理。
            log.warn("未知的补偿任务类型，跳过 orderNo={} type={}",
                    task.getOrderNo(), task.getType());
            return;
        }
        try {
            ResultChecks.check(accountClient.unfreeze(Map.of(
                    "userId", task.getUserId(),
                    "amount", task.getAmount(),
                    "orderNo", task.getOrderNo())));
            compensationMapper.markDone(task.getId());
            meterRegistry.counter("ticket.order.compensation", "result", "success").increment();
        } catch (RuntimeException e) {
            int attempts = task.getAttempts() + 1;
            LocalDateTime nextRetryAt = LocalDateTime.now().plusSeconds(backoffSeconds(attempts));
            try {
                compensationMapper.reschedule(
                        task.getId(), attempts, nextRetryAt, truncate(e.getMessage()));
            } catch (RuntimeException persistError) {
                // 连重试信息都写不进去（典型是数据库不可用）：任务保持原样，
                // 下一轮扫描会再次取到它。这里只记录，不让异常冒泡影响同批任务。
                log.error("补偿任务重试信息写入失败 orderNo={} taskId={}",
                        task.getOrderNo(), task.getId(), persistError);
            }

            meterRegistry.counter("ticket.order.compensation", "result", "retry").increment();
            if (attempts >= props.getAlertAfterAttempts()) {
                log.error("补偿任务重试次数超过阈值 orderNo={} attempts={} nextRetryAt={}",
                        task.getOrderNo(), attempts, nextRetryAt, e);
            } else {
                log.warn("解冻补偿失败，将重试 orderNo={} attempts={} nextRetryAt={} error={}",
                        task.getOrderNo(), attempts, nextRetryAt, e.getMessage());
            }
        }
    }

    /**
     * 指数退避：initial、2×initial、4×initial……封顶 max。
     * 用循环而不是移位，避免配置很大时溢出。
     */
    private long backoffSeconds(int attempts) {
        long initial = Math.max(1, props.getInitialBackoffSeconds());
        long max = Math.max(initial, props.getMaxBackoffSeconds());
        long delay = initial;
        for (int i = 1; i < attempts && delay < max; i++) {
            delay = Math.min(delay * 2, max);
        }
        return Math.min(delay, max);
    }

    private void refreshPendingAge() {
        try {
            LocalDateTime oldest = compensationMapper.selectOldestPendingCreatedAt();
            long age = oldest == null
                    ? 0
                    : Math.max(0, Duration.between(oldest, LocalDateTime.now()).getSeconds());
            pendingAgeSeconds.set(age);
        } catch (RuntimeException e) {
            log.warn("更新补偿任务积压时长失败", e);
        }
    }

    private static String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= LAST_ERROR_MAX_LENGTH
                ? message
                : message.substring(0, LAST_ERROR_MAX_LENGTH);
    }
}
