package com.ticketcloud.movie.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.movie.entity.Movie;
import com.ticketcloud.movie.mapper.MovieMapper;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class MovieService {

    private final MovieMapper movieMapper;

    public MovieService(MovieMapper movieMapper) {
        this.movieMapper = movieMapper;
    }

    public List<Movie> listOnShow() {
        return movieMapper.selectList(
                Wrappers.<Movie>lambdaQuery()
                        .eq(Movie::getStatus, 1)
                        .orderByDesc(Movie::getRating));
    }

    public Movie getById(Long id) {
        Movie m = movieMapper.selectById(id);
        if (m == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "影片不存在");
        }
        return m;
    }
}
