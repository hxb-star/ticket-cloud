package com.ticketcloud.movie.controller;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.movie.entity.Movie;
import com.ticketcloud.movie.service.MovieService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/movie")
public class MovieController {

    private final MovieService movieService;

    public MovieController(MovieService movieService) {
        this.movieService = movieService;
    }

    @GetMapping("/list")
    public Result<List<Movie>> list() {
        return Result.success(movieService.listOnShow());
    }

    @GetMapping("/{id}")
    public Result<Movie> detail(@PathVariable Long id) {
        return Result.success(movieService.getById(id));
    }
}
