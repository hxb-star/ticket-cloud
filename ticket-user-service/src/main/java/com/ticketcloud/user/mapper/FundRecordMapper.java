package com.ticketcloud.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.user.entity.FundRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

/**
 * 资金流水的状态转换。
 *
 * 条件 UPDATE 同时承担幂等和并发控制：
 * 只有 FROZEN 能迁移到 DEDUCTED / RELEASED，返回 0 行说明这笔流水
 * 已经被另一个调用处理过，或者订单号/金额对不上。
 *
 * WHERE 里带上 user_id 和 amount，防止「同订单号、不同金额」的异常调用
 * 被误判成幂等成功。
 */
@Mapper
public interface FundRecordMapper extends BaseMapper<FundRecord> {

    /**
     * 用自定义 SQL 而不是 QueryWrapper.select()：
     * 后者会立即解析 lambda 列名，在纯 Mockito 单测里会抛 lambda cache 异常。
     */
    @Select("SELECT * FROM fund_record WHERE order_no = #{orderNo}")
    FundRecord selectByOrderNo(@Param("orderNo") String orderNo);

    @Update("UPDATE fund_record SET status = 'DEDUCTED' " +
            "WHERE order_no = #{orderNo} AND user_id = #{userId} " +
            "AND amount = #{amount} AND status = 'FROZEN'")
    int markDeducted(@Param("orderNo") String orderNo,
                     @Param("userId") Long userId,
                     @Param("amount") BigDecimal amount);

    @Update("UPDATE fund_record SET status = 'RELEASED' " +
            "WHERE order_no = #{orderNo} AND user_id = #{userId} " +
            "AND amount = #{amount} AND status = 'FROZEN'")
    int markReleased(@Param("orderNo") String orderNo,
                     @Param("userId") Long userId,
                     @Param("amount") BigDecimal amount);
}
