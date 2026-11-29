package com.ticketcloud.order.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticketcloud.order.entity.OrderItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface OrderItemMapper extends BaseMapper<OrderItem> {

    @Select("SELECT id, order_no, seat_id, price FROM order_item WHERE order_no = #{orderNo}")
    List<OrderItem> findByOrderNo(@Param("orderNo") String orderNo);
}
