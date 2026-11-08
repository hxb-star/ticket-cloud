package com.ticketcloud.seat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.seat.entity.Seat;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface SeatMapper extends BaseMapper<Seat> {

    /**
     * 把座位置为「已锁」。
     *
     * WHERE 里 status = 0 是原子性的检查，影响行数就是「真正抢到几个座位」。
     * OR order_no = #{orderNo} 是为了幂等 —— 同一订单重试时，那些行已经是
     * 本订单锁的（status 已经是 1），没有这个条件重试会匹配 0 行，被误判成
     * 「座位被抢」。
     */
    @Update("""
            <script>
            UPDATE seat SET status = 1, order_no = #{orderNo}, lock_expire_at = #{expireAt}
            WHERE schedule_id = #{scheduleId}
              AND (status = 0 OR order_no = #{orderNo})
              AND id IN
              <foreach collection='seatIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            </script>
            """)
    int lockSeats(@Param("scheduleId") Long scheduleId,
                  @Param("seatIds") List<Long> seatIds,
                  @Param("orderNo") String orderNo,
                  @Param("expireAt") LocalDateTime expireAt);

    /**
     * 释放座位，退回可售。
     *
     * 条件里带 order_no = #{orderNo} 是防止【误释放别人的座位】——
     * 没有这个条件，一个错误的 orderNo 就能把别人锁着的座位放掉。
     */
    @Update("""
            <script>
            UPDATE seat SET status = 0, order_no = NULL, lock_expire_at = NULL
            WHERE schedule_id = #{scheduleId}
              AND order_no = #{orderNo}
              AND status = 1
              AND id IN
              <foreach collection='seatIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            </script>
            """)
    int releaseSeats(@Param("scheduleId") Long scheduleId,
                     @Param("seatIds") List<Long> seatIds,
                     @Param("orderNo") String orderNo);

    /**
     * 扫描过期占位，供 SeatReclaimService 兜底回收。
     *
     * 只按时间筛出候选，最终是否释放必须再查订单状态 —— 已支付订单的座位
     * 也会满足这个条件（支付不会更新 seat 表），不能直接释放。
     * ORDER BY lock_expire_at 让最早过期的先处理；LIMIT 防止一次扫全表。
     */
    @Select("""
            SELECT id, schedule_id, order_no, status, lock_expire_at
            FROM seat
            WHERE status = 1
              AND lock_expire_at IS NOT NULL
              AND lock_expire_at < #{threshold}
            ORDER BY lock_expire_at ASC
            LIMIT #{limit}
            """)
    List<Seat> selectExpiredLocks(@Param("threshold") LocalDateTime threshold,
                                  @Param("limit") int limit);

    /**
     * 把已支付订单的座位从「已锁」推进到「已售」。
     *
     * 条件带 order_no 和 status = 1：座位可能在本轮扫描期间被释放或被别人锁走，
     * 盲目按 id 更新会改错数据。order_no / lock_expire_at 保留作为审计。
     */
    @Update("""
            <script>
            UPDATE seat SET status = 2
            WHERE schedule_id = #{scheduleId}
              AND order_no = #{orderNo}
              AND status = 1
              AND id IN
              <foreach collection='seatIds' item='id' open='(' separator=',' close=')'>#{id}</foreach>
            </script>
            """)
    int markSold(@Param("scheduleId") Long scheduleId,
                 @Param("orderNo") String orderNo,
                 @Param("seatIds") List<Long> seatIds);
}
