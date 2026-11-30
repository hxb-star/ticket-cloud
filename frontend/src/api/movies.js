import { http } from './request'

export function listMovies() {
  return http.get('/movie/list')
}

export function getMovie(id) {
  return http.get(`/movie/${id}`)
}
