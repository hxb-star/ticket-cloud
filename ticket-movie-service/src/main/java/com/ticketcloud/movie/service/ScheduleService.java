package com.ticketcloud.movie.service;

import com.alibaba.csp.sentinel.annotation.SentinelResource;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.movie.client.SeatInitClient;
import com.ticketcloud.movie.dto.AdminScheduleView;
import com.ticketcloud.movie.dto.ScheduleDetail;
import com.ticketcloud.movie.dto.ScheduleUpsertRequest;
import com.ticketcloud.movie.entity.Cinema;
import com.ticketcloud.movie.entity.Movie;
import com.ticketcloud.movie.entity.Schedule;
import com.ticketcloud.movie.mapper.CinemaMapper;
import com.ticketcloud.movie.mapper.MovieMapper;
import com.ticketcloud.movie.mapper.ScheduleMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class ScheduleService {

    private final ScheduleMapper scheduleMapper;
    private final MovieMapper movieMapper;
    private final CinemaMapper cinemaMapper;
    private final SeatInitClient seatInitClient;

    public ScheduleService(ScheduleMapper scheduleMapper,
                           MovieMapper movieMapper,
                           CinemaMapper cinemaMapper,
                           SeatInitClient seatInitClient) {
        this.scheduleMapper = scheduleMapper;
        this.movieMapper = movieMapper;
        this.cinemaMapper = cinemaMapper;
        this.seatInitClient = seatInitClient;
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

    public List<AdminScheduleView> listAll(Long movieId, LocalDate date, Integer status) {
        List<Schedule> schedules = scheduleMapper.selectList(
                Wrappers.<Schedule>lambdaQuery()
                        .eq(movieId != null, Schedule::getMovieId, movieId)
                        .eq(status != null, Schedule::getStatus, status)
                        .ge(date != null, Schedule::getStartTime,
                                date == null ? null : date.atStartOfDay())
                        .lt(date != null, Schedule::getStartTime,
                                date == null ? null : date.plusDays(1).atStartOfDay())
                        .orderByDesc(Schedule::getStartTime));

        if (schedules.isEmpty()) {
            return List.of();
        }

        Set<Long> movieIds = schedules.stream().map(Schedule::getMovieId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> cinemaIds = schedules.stream().map(Schedule::getCinemaId)
                .filter(Objects::nonNull).collect(Collectors.toSet());

        Map<Long, Movie> movies = movieIds.isEmpty() ? Map.of()
                : movieMapper.selectBatchIds(movieIds).stream()
                .collect(Collectors.toMap(Movie::getId, Function.identity()));
        Map<Long, Cinema> cinemas = cinemaIds.isEmpty() ? Map.of()
                : cinemaMapper.selectBatchIds(cinemaIds).stream()
                .collect(Collectors.toMap(Cinema::getId, Function.identity()));

        return schedules.stream().map(s -> {
            AdminScheduleView v = new AdminScheduleView();
            v.setId(s.getId());
            v.setMovieId(s.getMovieId());
            v.setCinemaId(s.getCinemaId());
            v.setHallName(s.getHallName());
            v.setStartTime(s.getStartTime());
            v.setEndTime(s.getEndTime());
            v.setPrice(s.getPrice());
            v.setStatus(s.getStatus());
            Movie movie = movies.get(s.getMovieId());
            if (movie != null) {
                v.setMovieTitle(movie.getTitle());
            }
            Cinema cinema = cinemas.get(s.getCinemaId());
            if (cinema != null) {
                v.setCinemaName(cinema.getName());
            }
            return v;
        }).toList();
    }

    @Transactional
    public Schedule create(ScheduleUpsertRequest req) {
        validate(req);

        Schedule schedule = new Schedule();
        apply(schedule, req);
        scheduleMapper.insert(schedule);

        try {
            Result<Integer> result = seatInitClient.init(Map.of(
                    "scheduleId", schedule.getId(),
                    "rows", 6,
                    "cols", 8));
            if (result == null || result.getCode() != ResultCode.SUCCESS.getCode()
                    || result.getData() == null || result.getData() <= 0) {
                throw new BusinessException(ResultCode.BUSINESS_ERROR,
                        "座位初始化失败，场次已回滚");
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ResultCode.BUSINESS_ERROR,
                    "座位初始化异常，场次已回滚");
        }

        return schedule;
    }

    public Schedule update(Long id, ScheduleUpsertRequest req) {
        validate(req);
        Schedule schedule = scheduleMapper.selectById(id);
        if (schedule == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "场次不存在");
        }
        apply(schedule, req);
        scheduleMapper.updateById(schedule);
        return schedule;
    }

    public void updateStatus(Long id, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "状态只能是 0 或 1");
        }
        Schedule schedule = scheduleMapper.selectById(id);
        if (schedule == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "场次不存在");
        }
        schedule.setStatus(status);
        scheduleMapper.updateById(schedule);
    }

    private void validate(ScheduleUpsertRequest req) {
        if (!req.getEndTime().isAfter(req.getStartTime())) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "结束时间必须晚于开始时间");
        }
        if (movieMapper.selectById(req.getMovieId()) == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "影片不存在");
        }
        if (cinemaMapper.selectById(req.getCinemaId()) == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "影院不存在");
        }
    }

    private void apply(Schedule schedule, ScheduleUpsertRequest req) {
        schedule.setMovieId(req.getMovieId());
        schedule.setCinemaId(req.getCinemaId());
        schedule.setHallName(req.getHallName().trim());
        schedule.setStartTime(req.getStartTime());
        schedule.setEndTime(req.getEndTime());
        schedule.setPrice(req.getPrice());
        schedule.setStatus(req.getStatus());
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
