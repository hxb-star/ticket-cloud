import { http } from './request'
import type { TicketResponse } from '@/types/api'

export function getMyTickets(): Promise<TicketResponse[]> {
  return http.get<TicketResponse[]>('/order/tickets/my')
}

export function getOrderTickets(orderNo: string): Promise<TicketResponse[]> {
  return http.get<TicketResponse[]>(
    `/order/${encodeURIComponent(orderNo)}/tickets`,
  )
}
