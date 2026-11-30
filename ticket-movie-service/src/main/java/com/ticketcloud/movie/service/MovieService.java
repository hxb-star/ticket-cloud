package com.ticketcloud.movie.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticketcloud.common.exception.BusinessException;
import com.ticketcloud.common.result.ResultCode;
import com.ticketcloud.movie.dto.MovieUpsertRequest;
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

    public List<Movie> listAll() {
        return movieMapper.selectList(
                Wrappers.<Movie>lambdaQuery().orderByAsc(Movie::getId));
    }

    public Movie create(MovieUpsertRequest req) {
        Movie movie = new Movie();
        apply(movie, req);
        movieMapper.insert(movie);
        return movie;
    }

    public Movie update(Long id, MovieUpsertRequest req) {
        Movie movie = getById(id);
        apply(movie, req);
        movieMapper.updateById(movie);
        return movie;
    }

    public void updateStatus(Long id, Integer status) {
        if (status == null || (status != 0 && status != 1)) {
            throw new BusinessException(ResultCode.BAD_REQUEST, "状态只能是 0 或 1");
        }
        Movie movie = getById(id);
        movie.setStatus(status);
        movieMapper.updateById(movie);
    }

    private void apply(Movie movie, MovieUpsertRequest req) {
        movie.setTitle(req.getTitle().trim());
        movie.setDirector(req.getDirector());
        movie.setActors(req.getActors());
        movie.setDurationMin(req.getDurationMin());
        movie.setRating(req.getRating());
        movie.setReleaseDate(req.getReleaseDate());
        movie.setStatus(req.getStatus());
    }
}
