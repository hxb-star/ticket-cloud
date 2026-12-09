package com.ticketcloud.seat.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.seat.config.SeatLockProperties;
import com.ticketcloud.seat.mapper.SeatMapper;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 选座占位。全项目并发正确性最关键的一个类。
 *
 * 核心不变量：**Redis 占位与数据库状态必须同进同退**。
 * 任何一步失败都要把已经发生的那一半撤回来，否则会留下幽灵占位
 * （库里可售、Redis 说被占），那个座位在 TTL 到期前谁都买不了。
 *
 * 顺序是「先占 Redis、再写库」，不是反过来：Redis 是廉价的快速失败闸门，
 * 绝大多数并发冲突在这一步就被挡掉，不会打到数据库。
 */
@Service
public class SeatLockService {

    private static final String KEY_PREFIX = "seat:occupy:";

    private final RedissonClient redisson;
    private final SeatMapper seatMapper;
    private final SeatLockProperties props;

    public SeatLockService(RedissonClient redisson, SeatMapper seatMapper, SeatLockProperties props) {
        this.redisson = redisson;
        this.seatMapper = seatMapper;
        this.props = props;
    }

    /**
     * 锁座。幂等：同一 orderNo 重复调用不会报错，也不会重复占位。
     */
    @Transactional(rollbackFor = Exception.class)
    public void lock(Long scheduleId, List<Long> seatIds, String orderNo) {
        if (seatIds == null || seatIds.isEmpty()) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "至少选择一个座位");
        }

        List<Long> acquired = new ArrayList<>(seatIds.size());

        // bucket.trySet实际上也是Redis SETNX, 作用是并发闸门、快速失败、挡流量
        // ① 逐个抢 Redis 占位。抢不到就把已抢到的放掉。
        for (Long seatId : seatIds) {
            RBucket<String> bucket = bucket(scheduleId, seatId);

            // 幂等：已经是本订单占的，跳过
            if (orderNo.equals(bucket.get())) {
                continue;
            }

            boolean ok = bucket.trySet(orderNo, props.getLockTtlMinutes(), TimeUnit.MINUTES);
            if (!ok) {
                rollbackRedis(scheduleId, acquired, orderNo);
                throw new BusinessException(ResultCode.SEAT_OCCUPIED, "座位已被占用，请重新选择");
            }
            acquired.add(seatId);
        }

        // ② 落库。影响行数必须等于座位数 —— 少了说明有座位已经售出，
        //   try catch 保证redis锁及时清除
        int rows = 0;
        try {
            rows = seatMapper.lockSeats(
                    scheduleId, seatIds, orderNo,
                    LocalDateTime.now().plusMinutes(props.getLockTtlMinutes()));
        } catch (Exception e) {
            rollbackRedis(scheduleId, acquired, orderNo);
            throw e;
        }

        if (rows < seatIds.size()) {
            // 不处理seat表座位释放，靠 Spring 事务回滚补 DB 这一半,靠rollbackRedis()手动补偿补 Redis 那一半。
            rollbackRedis(scheduleId, acquired, orderNo);
            throw new BusinessException(ResultCode.SEAT_OCCUPIED, "座位已售出，请重新选择");
        }
    }

    /**
     * 释放占位。订单取消、超时关单时调用。
     *
     * 不抛异常：释放失败是个「漏网之鱼」问题 —— Redis 占位会因 TTL 过期，
     * 数据库里的 status=1 则由 SeatReclaimService 的定时回收任务兜底。
     * 抛异常会让调用方以为整个关单流程失败了，而实际上订单状态已经是
     * CANCELLED —— 那种不一致比多占一会儿座位严重得多。
     */
    public void release(Long scheduleId, List<Long> seatIds, String orderNo) {
        if (seatIds == null || seatIds.isEmpty()) {
            return;
        }
        rollbackRedis(scheduleId, seatIds, orderNo);
        seatMapper.releaseSeats(scheduleId, seatIds, orderNo);
    }

    /**
     * 把一批座位在 Redis 上的占位撤掉。
     *
     * 删之前必须核对 value 仍是本订单 —— 直接 delete 是危险的：
     * 如果本订单的 TTL 已经到期、座位被另一个订单抢走了，无脑 delete
     * 会把别人正在付款的座位弄没。
     */
    private void rollbackRedis(Long scheduleId, List<Long> seatIds, String orderNo) {
        for (Long seatId : seatIds) {
            RBucket<String> bucket = bucket(scheduleId, seatId);
            if (orderNo.equals(bucket.get())) {
                bucket.delete();
            }
        }
    }

    private RBucket<String> bucket(Long scheduleId, Long seatId) {
        return redisson.getBucket(KEY_PREFIX + scheduleId + ":" + seatId);
    }
}
