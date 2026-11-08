import { http } from './request'
import type { Schedule, ScheduleDetail } from '@/types/api'

export function listSchedules(movieId: number): Promise<Schedule[]> {
  return http.get<Schedule[]>('/schedule/list', { params: { movieId } })
}

export function getSchedule(scheduleId: number, silent = false): Promise<ScheduleDetail> {
  return http.get<ScheduleDetail>(`/schedule/${scheduleId}`, { silent })
}
