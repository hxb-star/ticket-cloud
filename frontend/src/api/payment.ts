import { http } from './request'
import type { PaymentStatus, PrepayResult } from '@/types/api'

/**
 * 获取微信 Native 支付二维码。
 *
 * 返回成功只代表支付单已创建；订单变成 PAID 需要等待微信回调，
 * 调用方必须轮询订单详情确认。
 */
export function prepay(payload: { orderNo: string }): Promise<PrepayResult> {
  return http.post<PrepayResult>('/payment/prepay', payload, { timeout: 20_000 })
}

export function getPayment(paymentNo: string): Promise<PaymentStatus> {
  return http.get<PaymentStatus>(`/payment/${encodeURIComponent(paymentNo)}`, {
    silent: true,
  })
}

/** 仅 mock 模式可用：模拟用户扫码付款。 */
export function simulatePay(paymentNo: string): Promise<void> {
  return http.post<void>(
    `/payment/mock/${encodeURIComponent(paymentNo)}/pay`,
    {},
    { timeout: 20_000 },
  )
}
