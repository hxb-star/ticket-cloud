import type {
  OrderResponse,
  ScheduleDetail,
  SeatView,
  TicketResponse,
} from './api'

/** 座位网格中的一个格子；null 表示该行列没有座位（渲染为占位） */
export interface SeatCell {
  rowNo: number
  colNo: number
  seat: SeatView | null
}

export interface OrderSeatLabel {
  seatId: number
  label: string
}

/**
 * 订单展示模型。
 *
 * OrderResponse 只有 scheduleId / seatIds，没有影片名、影院、开场时间、座位行列；
 * 这些信息由 useOrderView 额外拉取场次详情和座位图后拼装。
 */
export interface OrderView {
  order: OrderResponse
  schedule: ScheduleDetail | null
  seats: OrderSeatLabel[]
  scheduleError: boolean
  seatError: boolean
}

/** 票据展示模型：TicketResponse 不含影片名、场次和座位行列，由 useTicketView 拼装。 */
export interface TicketView {
  ticket: TicketResponse
  schedule: ScheduleDetail | null
  seatLabel: string
}
