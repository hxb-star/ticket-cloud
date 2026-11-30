import { http } from './request'

export function getMyTickets() {
  return http.get('/order/tickets/my')
}

export function getOrderTickets(orderNo) {
  return http.get(`/order/${encodeURIComponent(orderNo)}/tickets`)
}
