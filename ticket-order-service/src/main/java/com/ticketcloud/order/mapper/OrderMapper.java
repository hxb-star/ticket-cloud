package com.ticketcloud.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.order.entity.OrderEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface OrderMapper extends BaseMapper<OrderEntity> {

    /**
     * 只查 order_no / status 两列，供 seat-service 的座位回收任务批量判断订单状态。
     *
     * 用自定义 SQL 而不是 QueryWrapper.select()：后者会立即解析 lambda 列名，
     * 在没有 MyBatis 上下文的纯 Mockito 单测里会抛 lambda cache 异常。
     * 表名 order 是 SQL 保留字，必须反引号。
     */
    @Select("""
            <script>
            SELECT order_no, status FROM `order`
            WHERE order_no IN
            <foreach collection='orderNos' item='no' open='(' separator=',' close=')'>#{no}</foreach>
            </script>
            """)
    List<OrderEntity> selectStatuses(@Param("orderNos") List<String> orderNos);

    /**
     * 取消订单的条件 UPDATE：只有 PENDING_PAYMENT 能进入 CANCELLED。
     *
     * 用自定义 SQL 而不是 Wrappers.lambdaUpdate().set(...)：
     * 后者会在构造时立即解析 lambda 列名，在没有 MyBatis 上下文的纯 Mockito
     * 单测里会抛 "can not find lambda cache for this entity"。
     *
     * 状态字符串必须与 OrderService.STATUS_PENDING / STATUS_CANCELLED 保持一致。
     */
    @Update("UPDATE `order` SET status = 'CANCELLED' " +
            "WHERE order_no = #{orderNo} AND status = 'PENDING_PAYMENT'")
    int markCancelled(@Param("orderNo") String orderNo);

    /**
     * 出票时推进订单：只有 PENDING_PAYMENT 能进入 COMPLETED。
     *
     * 与 markCancelled 同理，用自定义 SQL 避免纯 Mockito 单测的 lambda cache 异常。
     * 状态字符串必须与 OrderService.STATUS_PENDING / STATUS_COMPLETED 保持一致。
     */
    @Update("UPDATE `order` SET status = 'COMPLETED', paid_at = #{paidAt} " +
            "WHERE order_no = #{orderNo} AND status = 'PENDING_PAYMENT'")
    int complete(@Param("orderNo") String orderNo, @Param("paidAt") LocalDateTime paidAt);

    /** 出票后读取订单快照，用于填充票据的 user_id / schedule_id。 */
    @Select("SELECT * FROM `order` WHERE order_no = #{orderNo}")
    OrderEntity findByOrderNo(@Param("orderNo") String orderNo);
}
