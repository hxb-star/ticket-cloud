import { computed, ref } from 'vue'
import { seatLabel, toCents } from '@/utils/format'

/**
 * 把后端返回的扁平行列列表拼成二维网格，并管理选中状态。
 */
export function useSeatGrid(seatMap, unitPrice, maxSeats = 6) {
  const selectedIds = ref([])

  const seatById = computed(() => {
    const map = new Map()
    for (const seat of seatMap.value?.seats ?? []) {
      map.set(seat.seatId, seat)
    }
    return map
  })

  const grid = computed(() => {
    const map = seatMap.value
    if (!map) return []

    const byPosition = new Map()
    for (const seat of map.seats) {
      byPosition.set(`${seat.rowNo}-${seat.colNo}`, seat)
    }

    const rows = []
    for (let rowNo = 1; rowNo <= map.rows; rowNo++) {
      const cells = []
      for (let colNo = 1; colNo <= map.cols; colNo++) {
        cells.push({
          rowNo,
          colNo,
          seat: byPosition.get(`${rowNo}-${colNo}`) ?? null,
        })
      }
      rows.push(cells)
    }
    return rows
  })

  const selectedSeats = computed(() =>
    selectedIds.value
      .map((id) => seatById.value.get(id))
      .filter((seat) => !!seat)
      .map((seat) => ({
        seatId: seat.seatId,
        label: seatLabel(seat.rowNo, seat.colNo),
      })),
  )

  const totalCents = computed(
    () => toCents(unitPrice.value) * selectedIds.value.length,
  )

  function isSelected(seatId) {
    return selectedIds.value.includes(seatId)
  }

  function toggle(seat) {
    if (seat.status !== 0) {
      return {
        ok: false,
        message: seat.status === 1 ? '该座位已被占用' : '该座位已售出',
      }
    }

    const index = selectedIds.value.indexOf(seat.seatId)
    if (index >= 0) {
      selectedIds.value.splice(index, 1)
      return { ok: true }
    }

    if (selectedIds.value.length >= maxSeats) {
      return { ok: false, message: `单次最多选择 ${maxSeats} 个座位` }
    }

    selectedIds.value.push(seat.seatId)
    return { ok: true }
  }

  function clear() {
    selectedIds.value = []
  }

  /** 座位图刷新后，移除已经被别人锁定的座位 */
  function pruneUnavailable() {
    selectedIds.value = selectedIds.value.filter(
      (id) => seatById.value.get(id)?.status === 0,
    )
  }

  return {
    grid,
    selectedIds,
    selectedSeats,
    totalCents,
    isSelected,
    toggle,
    clear,
    pruneUnavailable,
  }
}
