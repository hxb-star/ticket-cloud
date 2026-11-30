import { http } from './request'

export function getSeatMap(scheduleId, silent = false) {
  return http.get(`/seat/map/${scheduleId}`, { silent })
}
