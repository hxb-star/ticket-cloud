import { http } from './request'
import type { CreateOrderRequest, OrderResponse } from '@/types/api'

export function createOrder(payload: CreateOrderRequest): Promise<OrderResponse> {
  return http.post<OrderResponse>('/order', payload, {
    // 下单经过 Seata 全局事务，耗时高于普通查询
    timeout: 20_000,
  })
}

export function getOrder(orderNo: string, silent = false): Promise<OrderResponse> {
  return http.get<OrderResponse>(`/order/${encodeURIComponent(orderNo)}`, { silent })
}

export function listMyOrders(): Promise<OrderResponse[]> {
  return http.get<OrderResponse[]>('/order/my')
}

export function cancelOrder(orderNo: string): Promise<void> {
  return http.post<void>(`/order/${encodeURIComponent(orderNo)}/cancel`)
}
