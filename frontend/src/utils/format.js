import dayjs from 'dayjs'

/** 展示用金额：45 → ¥45.00 */
export function formatMoney(value) {
  if (value === null || value === undefined || value === '') return '¥0.00'
  const n = Number(value)
  if (Number.isNaN(n)) return '¥0.00'
  return `¥${n.toFixed(2)}`
}

/** 金额转「分」，前端只用于展示计算，最终金额以服务端为准 */
export function toCents(value) {
  const n = Number(value)
  return Number.isNaN(n) ? 0 : Math.round(n * 100)
}

export function formatDate(iso) {
  if (!iso) return '—'
  return dayjs(iso).format('YYYY-MM-DD')
}

export function formatTime(iso) {
  if (!iso) return '—'
  return dayjs(iso).format('HH:mm')
}

export function formatDateTime(iso) {
  if (!iso) return '—'
  return dayjs(iso).format('YYYY-MM-DD HH:mm')
}

export function formatDuration(minutes) {
  if (!minutes || minutes <= 0) return '—'
  const h = Math.floor(minutes / 60)
  const m = minutes % 60
  return h > 0 ? `${h}小时${m > 0 ? `${m}分` : ''}` : `${m}分钟`
}

const WEEKDAYS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

export function weekdayLabel(iso) {
  return WEEKDAYS[dayjs(iso).day()] ?? ''
}

export function seatLabel(rowNo, colNo) {
  return `${rowNo}排${colNo}座`
}

export function releaseYear(iso) {
  if (!iso) return ''
  return dayjs(iso).format('YYYY')
}
