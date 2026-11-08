import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import dayjs from 'dayjs'

/**
 * 倒计时。
 *
 * 每秒用「目标时间 - 当前时间」重新计算，而不是简单减一 ——
 * 浏览器后台标签页会被节流，恢复时用减法才能保证准确。
 */
export function useCountdown(
  source: () => string | null | undefined,
  onExpire?: () => void,
) {
  const remaining = ref(0)
  let timer: number | null = null
  let fired = false

  function tick(): void {
    const target = source()
    remaining.value = target
      ? Math.max(0, dayjs(target).diff(dayjs(), 'second'))
      : 0

    if (remaining.value === 0 && !fired) {
      fired = true
      onExpire?.()
    }
  }

  function stop(): void {
    if (timer !== null) {
      window.clearInterval(timer)
      timer = null
    }
  }

  function start(): void {
    stop()
    tick()
    timer = window.setInterval(tick, 1000)
  }

  const text = computed(() => {
    const total = remaining.value
    const h = Math.floor(total / 3600)
    const m = Math.floor((total % 3600) / 60)
    const s = total % 60
    const pad = (n: number) => String(n).padStart(2, '0')
    return h > 0 ? `${pad(h)}:${pad(m)}:${pad(s)}` : `${pad(m)}:${pad(s)}`
  })

  const urgent = computed(() => remaining.value > 0 && remaining.value <= 120)
  const expired = computed(() => remaining.value === 0)

  function onVisibilityChange(): void {
    if (document.visibilityState === 'visible') tick()
  }

  watch(source, () => {
    fired = false
    tick()
  })

  onMounted(() => {
    start()
    document.addEventListener('visibilitychange', onVisibilityChange)
  })

  onUnmounted(() => {
    stop()
    document.removeEventListener('visibilitychange', onVisibilityChange)
  })

  return { remaining, text, urgent, expired, start, stop }
}
