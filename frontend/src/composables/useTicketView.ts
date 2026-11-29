import { ref, shallowRef } from 'vue'
import type { ScheduleDetail, SeatView, TicketResponse } from '@/types/api'
import type { TicketView } from '@/types/view'
import { useScheduleCacheStore } from '@/stores/scheduleCache'
import { seatLabel } from '@/utils/format'

/** 把票据拼成可展示模型：补场次详情和座位行列，单个请求失败时降级。 */
export function useTicketView() {
  const cache = useScheduleCacheStore()
  const views = shallowRef<TicketView[]>([])
  const loading = ref(false)

  async function build(tickets: TicketResponse[]): Promise<void> {
    loading.value = true
    try {
      const scheduleIds = [...new Set(tickets.map((t) => t.scheduleId))]
      const schedules = new Map<number, ScheduleDetail | null>()
      const seats = new Map<number, Map<number, SeatView>>()

      await Promise.all(
        scheduleIds.map(async (scheduleId) => {
          const [scheduleResult, seatMapResult] = await Promise.allSettled([
            cache.fetchSchedule(scheduleId),
            cache.fetchSeatMap(scheduleId),
          ])
          schedules.set(
            scheduleId,
            scheduleResult.status === 'fulfilled' ? scheduleResult.value : null,
          )
          seats.set(
            scheduleId,
            new Map(
              (seatMapResult.status === 'fulfilled'
                ? seatMapResult.value.seats
                : []
              ).map((seat) => [seat.seatId, seat]),
            ),
          )
        }),
      )

      views.value = tickets.map((ticket) => {
        const seat = seats.get(ticket.scheduleId)?.get(ticket.seatId)
        return {
          ticket,
          schedule: schedules.get(ticket.scheduleId) ?? null,
          seatLabel: seat
            ? seatLabel(seat.rowNo, seat.colNo)
            : '座位信息不可用',
        }
      })
    } finally {
      loading.value = false
    }
  }

  return { views, loading, build }
}
