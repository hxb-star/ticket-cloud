import { http } from './request'
import type { PayRequest } from '@/types/api'

/**
 * 模拟支付。
 *
 * 返回成功只代表「支付请求已受理」——支付服务写流水并发送 Kafka 事件，
 * 订单服务异步消费后才把订单改成 PAID。调用方必须轮询订单详情确认。
 */
export function payOrder(payload: PayRequest): Promise<void> {
  return http.post<void>('/payment', payload, { timeout: 20_000 })
}
