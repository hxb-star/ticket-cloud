package com.ticketcloud.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.order.entity.TicketEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 用自定义 SQL 而不是 lambdaQuery：与 OrderMapper 的 markCancelled 同理，
 * 纯 Mockito 单测没有 MyBatis 上下文，lambda 列名解析会抛异常。
 */
@Mapper
public interface TicketMapper extends BaseMapper<TicketEntity> {

    @Select("SELECT * FROM ticket WHERE user_id = #{userId} ORDER BY issued_at DESC")
    List<TicketEntity> findByUserId(@Param("userId") Long userId);

    @Select("SELECT * FROM ticket WHERE order_no = #{orderNo} ORDER BY issued_at DESC")
    List<TicketEntity> findByOrderNo(@Param("orderNo") String orderNo);
}
