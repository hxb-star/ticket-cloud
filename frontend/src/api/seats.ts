import { http } from './request'
import type { SeatMapResponse } from '@/types/api'

export function getSeatMap(scheduleId: number, silent = false): Promise<SeatMapResponse> {
  return http.get<SeatMapResponse>(`/seat/map/${scheduleId}`, { silent })
}
