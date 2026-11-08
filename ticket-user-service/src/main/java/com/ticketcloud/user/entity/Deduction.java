package com.ticketcloud.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 历史扣款流水。
 *
 * 新代码不再写入本表：资金流水的唯一事实源是 {@link FundRecord}。
 * 保留它只是为了历史实扣数据可查；不要删除，也不要再用它做幂等判断。
 */
@Deprecated
@TableName("deduction")
public class Deduction {

    /** 主键，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 订单号，唯一 */
    private String orderNo;
    /** 扣款用户 ID，关联 user.id */
    private Long userId;
    /** 扣款金额（元） */
    private BigDecimal amount;
    /** 扣款时间 */
    private LocalDateTime createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
