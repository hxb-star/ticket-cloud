package com.ticketcloud.movie.controller.admin;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.movie.entity.Cinema;
import com.ticketcloud.movie.mapper.CinemaMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/admin/cinema")
public class AdminCinemaController {

    private final CinemaMapper cinemaMapper;

    public AdminCinemaController(CinemaMapper cinemaMapper) {
        this.cinemaMapper = cinemaMapper;
    }

    @GetMapping("/list")
    public Result<List<Cinema>> list() {
        return Result.success(cinemaMapper.selectList(
                Wrappers.<Cinema>lambdaQuery().orderByAsc(Cinema::getId)));
    }
}
