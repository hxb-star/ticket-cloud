package com.ticketcloud.movie.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

public class MovieUpsertRequest {

    @NotBlank(message = "片名不能为空")
    @Size(max = 128, message = "片名最多 128 字")
    private String title;

    @Size(max = 64, message = "导演最多 64 字")
    private String director;

    @Size(max = 255, message = "主演最多 255 字")
    private String actors;

    @NotNull(message = "片长不能为空")
    @Min(value = 1, message = "片长必须大于 0")
    private Integer durationMin;

    @DecimalMin(value = "0.0", message = "评分最低 0.0")
    @DecimalMax(value = "10.0", message = "评分最高 10.0")
    private BigDecimal rating;

    @NotNull(message = "上映日期不能为空")
    private LocalDate releaseDate;

    @NotNull(message = "状态不能为空")
    @Min(value = 0, message = "状态只能是 0 或 1")
    @Max(value = 1, message = "状态只能是 0 或 1")
    private Integer status;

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
