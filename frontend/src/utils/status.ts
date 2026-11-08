import type { OrderStatus, SeatStatus } from '@/types/api'

type TagType = 'primary' | 'success' | 'info' | 'warning' | 'danger'

export interface StatusMeta {
  label: string
  type: TagType
  hint?: string
}

export const ORDER_STATUS_META: Record<OrderStatus, StatusMeta> = {
  PENDING_PAYMENT: {
    label: '待支付',
    type: 'warning',
    hint: '未支付订单将在倒计时结束后自动取消',
  },
  PAID_UNSETTLED: {
    label: '支付确认中',
    type: 'warning',
    hint: '支付已到账，正在完成结算',
  },
  PAID: {
    label: '已支付',
    type: 'success',
    hint: '支付成功，祝您观影愉快',
  },
  COMPLETED: {
    label: '已完成',
    type: 'info',
    hint: '本次观影已结束',
  },
  CANCELLED: {
    label: '已取消',
    type: 'info',
    hint: '订单已取消，座位已释放',
  },
  REFUNDED: {
    label: '已退款',
    type: 'danger',
    hint: '款项已退回账户',
  },
}

export function orderStatusMeta(status: string): StatusMeta {
  return (
    ORDER_STATUS_META[status as OrderStatus] ?? {
      label: status || '未知状态',
      type: 'info',
    }
  )
}

export const SEAT_STATUS_META: Record<SeatStatus, { label: string }> = {
  0: { label: '可售' },
  1: { label: '已锁' },
  2: { label: '已售' },
}
