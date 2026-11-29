/** 后端统一响应体：{ code, message, data }，成功 code = 200 */
export interface ApiEnvelope<T> {
  code: number
  message: string
  data: T
  success?: boolean
}

export interface Movie {
  id: number
  title: string
  director: string
  actors: string
  durationMin: number
  rating: number
  releaseDate: string
  status: number
}

export interface Schedule {
  id: number
  movieId: number
  cinemaId: number
  hallName: string
  startTime: string
  endTime: string
  price: number
  status: number
}

export interface ScheduleDetail {
  scheduleId: number
  hallName: string
  startTime: string
  endTime: string
  price: number
  movieId: number
  movieTitle: string
  durationMin: number
  cinemaId: number
  cinemaName: string
  cinemaAddress: string
}

/** 座位状态：0 可售 / 1 已锁 / 2 已售 */
export type SeatStatus = 0 | 1 | 2

export interface SeatView {
  seatId: number
  rowNo: number
  colNo: number
  status: SeatStatus
}

export interface SeatMapResponse {
  scheduleId: number
  rows: number
  cols: number
  seats: SeatView[]
}

export type OrderStatus =
  | 'PENDING_PAYMENT'
  | 'PAID'
  | 'COMPLETED'
  | 'CANCELLED'
  | 'REFUNDED'

export interface OrderResponse {
  orderNo: string
  userId: number
  scheduleId: number
  seatIds: number[]
  totalAmount: number
  status: OrderStatus
  expireAt: string
  createdAt: string | null
}

export type TicketStatus = 'VALID' | 'USED' | 'REFUNDED'

export interface TicketResponse {
  ticketNo: string
  orderNo: string
  scheduleId: number
  seatId: number
  price: number
  status: TicketStatus
  issuedAt: string
}

export interface LoginRequest {
  username: string
  password: string
}

export interface UserInfo {
  userId: number
  username: string
  nickname: string
}

export interface LoginResponse extends UserInfo {
  token: string
}

export interface RegisterRequest {
  username: string
  password: string
  nickname?: string
  phone?: string
}

export interface ProfileResponse {
  userId: number
  username: string
  nickname: string | null
  phone: string | null
}

export interface CreateOrderRequest {
  scheduleId: number
  seatIds: number[]
}

export interface PayRequest {
  orderNo: string
  channel?: string
}

export interface PrepayResult {
  paymentNo: string
  codeUrl: string
  expiresAt: string
  mock: boolean
}

export interface PaymentStatus {
  paymentNo: string
  orderNo: string
  status: string
  tradeState: string
  paidAt: string | null
}
