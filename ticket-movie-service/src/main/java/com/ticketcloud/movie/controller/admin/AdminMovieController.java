package com.ticketcloud.movie.controller.admin;

import com.ticketcloud.common.result.Result;
import com.ticketcloud.movie.dto.MovieUpsertRequest;
import com.ticketcloud.movie.entity.Movie;
import com.ticketcloud.movie.service.MovieService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/admin/movie")
public class AdminMovieController {

    private final MovieService movieService;

    public AdminMovieController(MovieService movieService) {
        this.movieService = movieService;
    }

    @GetMapping("/list")
    public Result<List<Movie>> list() {
        return Result.success(movieService.listAll());
    }

    @PostMapping
    public Result<Movie> create(@Valid @RequestBody MovieUpsertRequest req) {
        return Result.success(movieService.create(req));
    }

    @PutMapping("/{id}")
    public Result<Movie> update(@PathVariable Long id,
                                @Valid @RequestBody MovieUpsertRequest req) {
        return Result.success(movieService.update(id, req));
    }

    @PatchMapping("/{id}/status")
    public Result<Void> updateStatus(@PathVariable Long id,
                                     @RequestParam Integer status) {
        movieService.updateStatus(id, status);
        return Result.success();
    }
}
