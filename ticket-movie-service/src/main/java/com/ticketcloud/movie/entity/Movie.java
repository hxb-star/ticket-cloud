package com.ticketcloud.movie.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDate;

@TableName("movie")
public class Movie {

    /** 主键，自增 */
    @TableId(type = IdType.AUTO)
    private Long id;
    /** 影片名 */
    private String title;
    /** 导演 */
    private String director;
    /** 主演，多人以英文逗号分隔 */
    private String actors;
    /** 片长（分钟） */
    private Integer durationMin;
    /** 评分，0.0 ~ 10.0 */
    private BigDecimal rating;
    /** 上映日期 */
    private LocalDate releaseDate;
    /** 影片状态：1 上架（可排片），0 下架 */
    private Integer status;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getDirector() { return director; }
    public void setDirector(String director) { this.director = director; }
    public String getActors() { return actors; }
    public void setActors(String actors) { this.actors = actors; }
    public Integer getDurationMin() { return durationMin; }
    public void setDurationMin(Integer durationMin) { this.durationMin = durationMin; }
    public BigDecimal getRating() { return rating; }
    public void setRating(BigDecimal rating) { this.rating = rating; }
    public LocalDate getReleaseDate() { return releaseDate; }
    public void setReleaseDate(LocalDate releaseDate) { this.releaseDate = releaseDate; }
    public Integer getStatus() { return status; }
    public void setStatus(Integer status) { this.status = status; }
}
