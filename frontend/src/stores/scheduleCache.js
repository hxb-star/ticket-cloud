import { reactive } from 'vue'
import { defineStore } from 'pinia'
import { getSchedule } from '@/api/schedules'
import { getSeatMap } from '@/api/seats'

const TTL_MS = 5 * 60 * 1000

/**
 * 订单列表/详情会反复用到场次和座位图。
 * 这里做一层轻量缓存 + in-flight 去重，避免同一场次被并发请求多次。
 *
 * 注意：选座页必须 force=true 获取最新座位状态，缓存只服务于订单展示。
 */
export const useScheduleCacheStore = defineStore('scheduleCache', () => {
  const schedules = reactive({})
  const seatMaps = reactive({})
  const loadedAt = reactive({})

  const inflight = new Map()

  function isFresh(key) {
    const at = loadedAt[key]
    return !!at && Date.now() - at < TTL_MS
  }

  async function fetchSchedule(scheduleId, force = false) {
    const key = `schedule:${scheduleId}`
    if (!force && isFresh(key) && schedules[scheduleId]) {
      return schedules[scheduleId]
    }

    const running = inflight.get(key)
    if (running) return running

    const promise = getSchedule(scheduleId, true)
      .then((data) => {
        schedules[scheduleId] = data
        loadedAt[key] = Date.now()
        return data
      })
      .finally(() => inflight.delete(key))

    inflight.set(key, promise)
    return promise
  }

  async function fetchSeatMap(scheduleId, force = false) {
    const key = `seats:${scheduleId}`
    if (!force && isFresh(key) && seatMaps[scheduleId]) {
      return seatMaps[scheduleId]
    }

    const running = inflight.get(key)
    if (running) return running

    const promise = getSeatMap(scheduleId, true)
      .then((data) => {
        seatMaps[scheduleId] = data
        loadedAt[key] = Date.now()
        return data
      })
      .finally(() => inflight.delete(key))

    inflight.set(key, promise)
    return promise
  }

  return { schedules, seatMaps, fetchSchedule, fetchSeatMap }
})
