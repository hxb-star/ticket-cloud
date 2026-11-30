import { http } from './request'

export function createOrder(payload) {
  return http.post('/order', payload, {
    // 下单经过 Seata 全局事务，耗时高于普通查询
    timeout: 20_000,
  })
}

export function getOrder(orderNo, silent = false) {
  return http.get(`/order/${encodeURIComponent(orderNo)}`, { silent })
}

export function listMyOrders() {
  return http.get('/order/my')
}

export function cancelOrder(orderNo) {
  return http.post(`/order/${encodeURIComponent(orderNo)}/cancel`)
}
