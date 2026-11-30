package com.ticketcloud.seat.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.seat.dto.SeatInitRequest;
import com.ticketcloud.seat.entity.Seat;
import com.ticketcloud.seat.mapper.SeatMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SeatInitServiceTest {

    private SeatMapper seatMapper;
    private SeatInitService service;

    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant =
                new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Seat.class);
    }

    @BeforeEach
    void setUp() {
        seatMapper = mock(SeatMapper.class);
        service = new SeatInitService(seatMapper);
    }

    private SeatInitRequest request(Long scheduleId, Integer rows, Integer cols) {
        SeatInitRequest req = new SeatInitRequest();
        req.setScheduleId(scheduleId);
        req.setRows(rows);
        req.setCols(cols);
        return req;
    }

    @Test
    void creates_six_by_eight_seats_when_empty() {
        when(seatMapper.selectCount(any())).thenReturn(0L);

        int count = service.init(request(1L, 6, 8));

        assertEquals(48, count);
        verify(seatMapper, times(48)).insert(any(Seat.class));
    }

    @Test
    void is_idempotent_when_seats_exist() {
        when(seatMapper.selectCount(any())).thenReturn(48L);

        int count = service.init(request(1L, 6, 8));

        assertEquals(48, count);
        verify(seatMapper, never()).insert(any(Seat.class));
    }

    @Test
    void rejects_oversized_grid() {
        assertThrows(BusinessException.class, () -> service.init(request(1L, 100, 100)));
        verify(seatMapper, never()).insert(any(Seat.class));
    }

    @Test
    void defaults_to_six_by_eight() {
        when(seatMapper.selectCount(any())).thenReturn(0L);

        assertEquals(48, service.init(request(1L, null, null)));
    }
}
