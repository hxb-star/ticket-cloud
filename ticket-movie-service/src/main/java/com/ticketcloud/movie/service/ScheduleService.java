package com.ticketcloud.movie.service;

import com.alibaba.csp.sentinel.annotation.SentinelResource;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.movie.dto.ScheduleDetail;
import com.ticketcloud.movie.entity.Cinema;
import com.ticketcloud.movie.entity.Movie;
import com.ticketcloud.movie.entity.Schedule;
import com.ticketcloud.movie.mapper.CinemaMapper;
import com.ticketcloud.movie.mapper.MovieMapper;
import com.ticketcloud.movie.mapper.ScheduleMapper;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ScheduleService {

    private final ScheduleMapper scheduleMapper;
    private final MovieMapper movieMapper;
    private final CinemaMapper cinemaMapper;

    public ScheduleService(ScheduleMapper scheduleMapper,
                           MovieMapper movieMapper,
                           CinemaMapper cinemaMapper) {
        this.scheduleMapper = scheduleMapper;
        this.movieMapper = movieMapper;
        this.cinemaMapper = cinemaMapper;
    }

    public List<Schedule> listByMovie(Long movieId) {
        return scheduleMapper.selectList(
                Wrappers.<Schedule>lambdaQuery()
                        .eq(Schedule::getMovieId, movieId)
                        .eq(Schedule::getStatus, 1)
                        .orderByAsc(Schedule::getStartTime));
    }

    /**
     * 场次详情。
     *
     * 影片或影院查不到时【不抛异常】，只是对应字段留空 ——
     * 影片下架不等于场次不存在，把整个接口打成 500 反而让用户看不到场次。
     * 这里刻意不做「查不到就报错」，因为那是把数据同步问题转嫁给了终端用户。
     */
    @SentinelResource(value = "scheduleDetail", blockHandler = "detailBlocked")
    public ScheduleDetail getDetail(Long scheduleId) {
        Schedule s = scheduleMapper.selectById(scheduleId);
        if (s == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "场次不存在");
        }

        Movie m = s.getMovieId() == null ? null : movieMapper.selectById(s.getMovieId());
        Cinema c = s.getCinemaId() == null ? null : cinemaMapper.selectById(s.getCinemaId());

        ScheduleDetail d = new ScheduleDetail();
        d.setScheduleId(s.getId());
        d.setHallName(s.getHallName());
        d.setStartTime(s.getStartTime());
        d.setEndTime(s.getEndTime());
        d.setPrice(s.getPrice());

        if (m != null) {
            d.setMovieId(m.getId());
            d.setMovieTitle(m.getTitle());
            d.setDurationMin(m.getDurationMin());
        }
        if (c != null) {
            d.setCinemaId(c.getId());
            d.setCinemaName(c.getName());
            d.setCinemaAddress(c.getAddress());
        }
        return d;
    }

    /**
     * 热点参数被限流时的降级响应。
     *
     * 必须是 public —— Sentinel 通过反射调用它。
     * 签名要和被保护方法一致（同返回值、同参数），末尾多一个 BlockException。
     */
    public ScheduleDetail detailBlocked(Long scheduleId, BlockException ex) {
        throw new BusinessException(ResultCode.BUSINESS_ERROR,
                "该场次访问过于集中，请稍后重试");
    }
}
