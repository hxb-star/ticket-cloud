package com.ticketcloud.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.order.entity.OrderCompensation;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 补偿任务的状态读写。
 *
 * 用自定义 SQL 而不是 QueryWrapper.select()：后者会立即解析 lambda 列名，
 * 在纯 Mockito 单测里会抛 lambda cache 异常。
 */
@Mapper
public interface OrderCompensationMapper extends BaseMapper<OrderCompensation> {

    @Select("SELECT * FROM order_compensation " +
            "WHERE status = 'PENDING' AND next_retry_at <= #{now} " +
            "ORDER BY next_retry_at LIMIT #{limit}")
    List<OrderCompensation> selectDue(@Param("now") LocalDateTime now,
                                      @Param("limit") int limit);

    @Select("SELECT * FROM order_compensation " +
            "WHERE order_no = #{orderNo} AND type = #{type} AND status = 'PENDING' LIMIT 1")
    OrderCompensation selectPending(@Param("orderNo") String orderNo,
                                    @Param("type") String type);

    @Update("UPDATE order_compensation SET status = 'DONE' " +
            "WHERE id = #{id} AND status = 'PENDING'")
    int markDone(@Param("id") Long id);

    @Update("UPDATE order_compensation SET attempts = #{attempts}, " +
            "next_retry_at = #{nextRetryAt}, last_error = #{lastError} " +
            "WHERE id = #{id} AND status = 'PENDING'")
    int reschedule(@Param("id") Long id,
                   @Param("attempts") int attempts,
                   @Param("nextRetryAt") LocalDateTime nextRetryAt,
                   @Param("lastError") String lastError);

    @Select("SELECT MIN(created_at) FROM order_compensation WHERE status = 'PENDING'")
    LocalDateTime selectOldestPendingCreatedAt();
}
