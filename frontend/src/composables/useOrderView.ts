import { ref, shallowRef } from 'vue'
import type { OrderResponse } from '@/types/api'
import type { OrderView } from '@/types/view'
import { useScheduleCacheStore } from '@/stores/scheduleCache'
import { seatLabel } from '@/utils/format'

/**
 * 把 OrderResponse 拼成可展示的 OrderView。
 *
 * OrderResponse 只有 scheduleId / seatIds；影片名、影院、开场时间、座位行列
 * 需要额外拉场次详情和座位图。单个请求失败时降级，不阻塞整个列表。
 */
export function useOrderView() {
  const cache = useScheduleCacheStore()
  const views = shallowRef<OrderView[]>([])
  const loading = ref(false)

  async function build(orders: OrderResponse[]): Promise<void> {
    loading.value = true
    try {
      views.value = await Promise.all(
        orders.map(async (order): Promise<OrderView> => {
          const [scheduleResult, seatMapResult] = await Promise.allSettled([
            cache.fetchSchedule(order.scheduleId),
            cache.fetchSeatMap(order.scheduleId),
          ])

          const schedule =
            scheduleResult.status === 'fulfilled' ? scheduleResult.value : null
          const seatMap =
            seatMapResult.status === 'fulfilled' ? seatMapResult.value : null

          const seatById = new Map(
            (seatMap?.seats ?? []).map((seat) => [seat.seatId, seat]),
          )

          const seats = order.seatIds.map((seatId) => {
            const seat = seatById.get(seatId)
            return {
              seatId,
              label: seat
                ? seatLabel(seat.rowNo, seat.colNo)
                : '座位信息不可用',
            }
          })

          return {
            order,
            schedule,
            seats,
            scheduleError: !schedule,
            seatError: !seatMap,
          }
        }),
      )
    } finally {
      loading.value = false
    }
  }

  return { views, loading, build }
}
