import { http } from './request'
import type { Movie } from '@/types/api'

export function listMovies(): Promise<Movie[]> {
  return http.get<Movie[]>('/movie/list')
}

export function getMovie(id: number): Promise<Movie> {
  return http.get<Movie>(`/movie/${id}`)
}
