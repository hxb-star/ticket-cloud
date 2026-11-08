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
 * 【这是兜底，不是唯一机制】——精确触发由 RocketMQ 定时消息负责
 * （见 OrderTimeoutPublisher / OrderTimeoutMessageListener），
 * 扫表负责兜住「消息丢了、消费失败、RocketMQ 不可用」的情况。
 * 只做扫表精度差、订单量大时扫表压力大；只做定时消息则丢一条就漏一单。两者互补。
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
