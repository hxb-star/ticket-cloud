import { http } from './request'

export function listSchedules(movieId) {
  return http.get('/schedule/list', { params: { movieId } })
}

export function getSchedule(scheduleId, silent = false) {
  return http.get(`/schedule/${scheduleId}`, { silent })
}
