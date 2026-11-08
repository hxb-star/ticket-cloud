package com.ticketcloud.seat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("seat")
public class Seat {

    /** 主键，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 所属场次 ID，关联 schedule.id */
    private Long scheduleId;
    /** 排号，从 1 开始 */
    private Integer rowNo;
    /** 座号（列号），从 1 开始 */
    private Integer colNo;
    /** 座位类型，预留字段，目前固定为 0 */
    private Integer seatType;
    /** 座位状态：0 可售 / 1 已锁 / 2 已售 */
    private Integer status;
    /** 锁定或售出该座位的订单号，空闲时为 null */
    private String orderNo;
    /** 占位到期时间；Redis TTL 与座位回收任务都以它为准 */
    private LocalDateTime lockExpireAt;
    /** 乐观锁版本号，每次更新 +1 */
    private Integer version;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getScheduleId() { return scheduleId; }
    public void setScheduleId(Long scheduleId) { this.scheduleId = scheduleId; }
    public Integer getRowNo() { return rowNo; }
    public void setRowNo(Integer rowNo) { this.rowNo = rowNo; }
    public Integer getColNo() { return colNo; }
    public void setColNo(Integer colNo) { this.colNo = colNo; }
    public Integer getSeatType() { return seatType; }
    public void setSeatType(Integer seatType) { this.seatType = seatType; }
    public Integer getStatus() { return status; }
    public void setStatus(Integer status) { this.status = status; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public LocalDateTime getLockExpireAt() { return lockExpireAt; }
    public void setLockExpireAt(LocalDateTime lockExpireAt) { this.lockExpireAt = lockExpireAt; }
    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }
}
