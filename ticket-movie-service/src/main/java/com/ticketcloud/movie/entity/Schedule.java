package com.ticketcloud.movie.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("schedule")
public class Schedule {

    /** 主键，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 影片 ID，关联 movie.id */
    private Long movieId;
    /** 影院 ID，关联 cinema.id */
    private Long cinemaId;
    /** 放映厅名称，例如「1 号厅」 */
    private String hallName;
    /** 放映开始时间 */
    private LocalDateTime startTime;
    /** 放映结束时间 */
    private LocalDateTime endTime;
    /** 场次票价（元） */
    private BigDecimal price;
    /** 场次状态：1 可售（上架），0 停售 */
    private Integer status;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getMovieId() { return movieId; }
    public void setMovieId(Long movieId) { this.movieId = movieId; }
    public Long getCinemaId() { return cinemaId; }
    public void setCinemaId(Long cinemaId) { this.cinemaId = cinemaId; }
    public String getHallName() { return hallName; }
    public void setHallName(String hallName) { this.hallName = hallName; }
    public LocalDateTime getStartTime() { return startTime; }
    public void setStartTime(LocalDateTime startTime) { this.startTime = startTime; }
    public LocalDateTime getEndTime() { return endTime; }
    public void setEndTime(LocalDateTime endTime) { this.endTime = endTime; }
    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }
    public Integer getStatus() { return status; }
    public void setStatus(Integer status) { this.status = status; }
}
