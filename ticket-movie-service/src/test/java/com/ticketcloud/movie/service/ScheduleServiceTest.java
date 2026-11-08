package com.ticketcloud.movie.service;

import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.movie.dto.ScheduleDetail;
import com.ticketcloud.movie.entity.Cinema;
import com.ticketcloud.movie.entity.Movie;
import com.ticketcloud.movie.entity.Schedule;
import com.ticketcloud.movie.mapper.CinemaMapper;
import com.ticketcloud.movie.mapper.MovieMapper;
import com.ticketcloud.movie.mapper.ScheduleMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ScheduleServiceTest {

    private ScheduleMapper scheduleMapper;
    private MovieMapper movieMapper;
    private CinemaMapper cinemaMapper;
    private ScheduleService scheduleService;

    @BeforeEach
    void setUp() {
        scheduleMapper = mock(ScheduleMapper.class);
        movieMapper = mock(MovieMapper.class);
        cinemaMapper = mock(CinemaMapper.class);
        scheduleService = new ScheduleService(scheduleMapper, movieMapper, cinemaMapper);
    }

    @Test
    void get_detail_rejects_unknown_schedule() {
        when(scheduleMapper.selectById(999L)).thenReturn(null);

        assertThrows(BusinessException.class, () -> scheduleService.getDetail(999L));
    }

    @Test
    void get_detail_merges_schedule_movie_and_cinema() {
        Schedule s = new Schedule();
        s.setId(1L);
        s.setMovieId(1L);
        s.setCinemaId(1L);
        s.setHallName("1 号厅");
        s.setStartTime(LocalDateTime.of(2026, 11, 1, 10, 0));
        s.setEndTime(LocalDateTime.of(2026, 11, 1, 12, 49));
        s.setPrice(new BigDecimal("45.00"));
        s.setStatus(1);

        Movie m = new Movie();
        m.setId(1L);
        m.setTitle("星际穿越");
        m.setDurationMin(169);

        Cinema c = new Cinema();
        c.setId(1L);
        c.setName("万达影城（中关村店）");
        c.setAddress("海淀区中关村大街 1 号");

        when(scheduleMapper.selectById(1L)).thenReturn(s);
        when(movieMapper.selectById(1L)).thenReturn(m);
        when(cinemaMapper.selectById(1L)).thenReturn(c);

        ScheduleDetail d = scheduleService.getDetail(1L);

        assertEquals(1L, d.getScheduleId());
        assertEquals("星际穿越", d.getMovieTitle());
        assertEquals(169, d.getDurationMin());
        assertEquals("万达影城（中关村店）", d.getCinemaName());
        assertEquals(0, new BigDecimal("45.00").compareTo(d.getPrice()));
    }

    @Test
    void get_detail_tolerates_missing_movie_without_npe() {
        // 影片被删或未同步时，返回场次本身而不是整个接口 500
        Schedule s = new Schedule();
        s.setId(2L);
        s.setMovieId(99L);
        s.setCinemaId(1L);
        s.setPrice(new BigDecimal("55.00"));
        when(scheduleMapper.selectById(2L)).thenReturn(s);
        when(movieMapper.selectById(99L)).thenReturn(null);
        when(cinemaMapper.selectById(1L)).thenReturn(new Cinema());

        ScheduleDetail d = assertDoesNotThrow(() -> scheduleService.getDetail(2L));
        assertNull(d.getMovieTitle());
        assertEquals(2L, d.getScheduleId());
    }

    @Test
    void list_by_movie_returns_empty_list_not_null() {
        when(scheduleMapper.selectList(any())).thenReturn(List.of());

        var list = scheduleService.listByMovie(1L);
        assertNotNull(list);
        assertTrue(list.isEmpty());
    }
}
