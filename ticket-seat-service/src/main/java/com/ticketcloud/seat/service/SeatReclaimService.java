package com.ticketcloud.seat.service;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.seat.client.OrderStatusClient;
import com.ticketcloud.seat.config.SeatLockProperties;
import com.ticketcloud.seat.entity.Seat;
import com.ticketcloud.seat.mapper.SeatMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 过期座位占位回收 —— 座位释放失败的最后一道兜底。
 *
 * 背景：order-service 取消订单时如果 release 调用失败，只记日志不重试；
 * Redis 占位会因 TTL 过期，但 seat.status 会永久停在 1，座位再也卖不出去。
 *
 * 做法：定时扫描 status=1 且 lock_expire_at 已过期的座位，按订单分组后
 * 向 order-service 批量查状态，再决定怎么收敛：
 *   - CANCELLED / REFUNDED  → 释放（status 1→0，Redis 删前核对 value）
 *   - PAID / COMPLETED      → 置售（status 1→2）
 *   - PENDING_PAYMENT / 查不到 / 查询失败 → 跳过，下一轮再处理
 *
 * 为什么不能纯按时间回收：支付成功不会更新 seat 表，已支付座位同样会出现
 * lock_expire_at 过期但 status=1 的状态，直接释放会把已售座位重新放出来。
 *
 * 单独一个 @Component（照 OrderTimeoutService 的惯例），避免纯业务 Service
 * 的单测因为 @Scheduled 莫名其妙地启动调度器。
 */
@Component
public class SeatReclaimService {

    private static final Logger log = LoggerFactory.getLogger(SeatReclaimService.class);

    /** 与 OrderService.STATUS_* 保持一致。seat-service 不跨服务引用 order 的类。 */
    private static final String STATUS_PAID_UNSETTLED = "PAID_UNSETTLED";
    private static final String STATUS_PAID = "PAID";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String STATUS_REFUNDED = "REFUNDED";

    /** 与 InternalOrderController 的单次上限保持一致。 */
    private static final int MAX_BATCH_SIZE = 500;

    private final SeatMapper seatMapper;
    private final SeatLockService seatLockService;
    private final OrderStatusClient orderStatusClient;
    private final SeatLockProperties props;
    private final MeterRegistry meterRegistry;

    public SeatReclaimService(SeatMapper seatMapper,
                              SeatLockService seatLockService,
                              OrderStatusClient orderStatusClient,
                              SeatLockProperties props,
                              MeterRegistry meterRegistry) {
        this.seatMapper = seatMapper;
        this.seatLockService = seatLockService;
        this.orderStatusClient = orderStatusClient;
        this.props = props;
        this.meterRegistry = meterRegistry;
    }

    @Scheduled(fixedDelayString = "${ticket.seat.reclaim.interval-ms:30000}")
    public void reclaimExpiredLocks() {
        if (!props.getReclaim().isEnabled()) {
            return;
        }

        int limit = Math.max(1, Math.min(props.getReclaim().getBatchSize(), MAX_BATCH_SIZE));
        LocalDateTime threshold = LocalDateTime.now()
                .minusMinutes(Math.max(0, props.getReclaim().getGraceMinutes()));

        List<Seat> expired = seatMapper.selectExpiredLocks(threshold, limit);
        if (expired.isEmpty()) {
            return;
        }

        Map<GroupKey, List<Seat>> groups = new LinkedHashMap<>();
        int orphan = 0;
        for (Seat seat : expired) {
            if (seat.getOrderNo() == null || seat.getOrderNo().isBlank()) {
                orphan++;
                continue;
            }
            groups.computeIfAbsent(
                            new GroupKey(seat.getScheduleId(), seat.getOrderNo()),
                            k -> new ArrayList<>())
                    .add(seat);
        }
        if (orphan > 0) {
            counter("skipped_orphan", orphan);
            log.warn("发现 {} 个 status=1 但 order_no 为空的座位，跳过", orphan);
        }
        if (groups.isEmpty()) {
            return;
        }

        List<String> orderNos = groups.keySet().stream()
                .map(GroupKey::orderNo)
                .distinct()
                .toList();

        Map<String, String> statuses;
        try {
            Result<Map<String, String>> result =
                    orderStatusClient.statuses(Map.of("orderNos", orderNos));
            if (result == null || !result.isSuccess()) {
                counter("query_error", groups.size());
                log.warn("查询订单状态失败 code={} message={}，本轮跳过 {} 个分组",
                        result == null ? "null" : result.getCode(),
                        result == null ? "null" : result.getMessage(),
                        groups.size());
                return;
            }
            statuses = result.getData() == null ? Map.of() : result.getData();
        } catch (RuntimeException e) {
            counter("query_error", groups.size());
            log.warn("查询订单状态异常，本轮跳过 {} 个分组", groups.size(), e);
            return;
        }

        int released = 0;
        int sold = 0;
        int skipped = 0;
        int failed = 0;

        for (Map.Entry<GroupKey, List<Seat>> entry : groups.entrySet()) {
            GroupKey key = entry.getKey();
            List<Long> seatIds = entry.getValue().stream().map(Seat::getId).toList();
            String status = statuses.get(key.orderNo());

            try {
                if (STATUS_CANCELLED.equals(status) || STATUS_REFUNDED.equals(status)) {
                    // release 内部会先核对 Redis value 再删 key，DB 更新也带 order_no 条件，幂等。
                    seatLockService.release(key.scheduleId(), seatIds, key.orderNo());
                    released += seatIds.size();
                    counter("released", seatIds.size());
                } else if (STATUS_PAID_UNSETTLED.equals(status)
                        || STATUS_PAID.equals(status)
                        || STATUS_COMPLETED.equals(status)) {
                    // PAID_UNSETTLED = 钱已到账、扣款还没完成。座位同样不能释放：
                    // 否则占位过期后会被别人买走，变成超卖。
                    seatMapper.markSold(key.scheduleId(), key.orderNo(), seatIds);
                    sold += seatIds.size();
                    counter("sold", seatIds.size());
                } else if (status == null) {
                    skipped += seatIds.size();
                    counter("skipped_missing", seatIds.size());
                    log.warn("订单不存在，跳过座位回收 orderNo={} seatIds={}",
                            key.orderNo(), seatIds);
                } else {
                    // PENDING_PAYMENT 等：等超时关单把它变成 CANCELLED 后自然被回收。
                    skipped += seatIds.size();
                    counter("skipped_" + status.toLowerCase(Locale.ROOT), seatIds.size());
                }
            } catch (RuntimeException e) {
                // 单个分组失败不能影响其余分组。
                failed++;
                counter("group_error", 1);
                log.error("座位回收失败 scheduleId={} orderNo={} seatIds={}",
                        key.scheduleId(), key.orderNo(), seatIds, e);
            }
        }

        // 只有跳过项时用 debug，避免一个长期 PENDING 的订单每 30 秒刷一条 info。
        if (released + sold + failed > 0) {
            log.info("座位回收：扫描 {}，释放 {}，置售 {}，跳过 {}，失败 {}",
                    expired.size(), released, sold, skipped, failed);
        } else {
            log.debug("座位回收：扫描 {}，全部跳过 {}", expired.size(), skipped);
        }
    }

    private void counter(String result, int count) {
        meterRegistry.counter("ticket.seat.reclaim", "result", result).increment(count);
    }

    private record GroupKey(Long scheduleId, String orderNo) {
    }
}
