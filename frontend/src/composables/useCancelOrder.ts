import { ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { cancelOrder } from '@/api/orders'

/**
 * 待支付订单的取消流程：二次确认 → 请求 → 成功提示。
 *
 * 失败原因（订单已支付、已取消、状态已变更）由 http 拦截器统一弹出，
 * 这里只返回是否成功，由调用方决定要不要刷新。
 */
export function useCancelOrder() {
  /** 正在取消的订单号；用于按钮 loading，同时防止重复点击 */
  const canceling = ref<string | null>(null)

  async function confirmAndCancel(orderNo: string): Promise<boolean> {
    if (canceling.value) return false

    try {
      await ElMessageBox.confirm(
        '取消后座位将立即释放，且不可恢复。确定取消该订单吗？',
        '取消订单',
        {
          confirmButtonText: '取消订单',
          cancelButtonText: '再想想',
          type: 'warning',
        },
      )
    } catch {
      return false
    }

    canceling.value = orderNo
    try {
      await cancelOrder(orderNo)
      ElMessage.success('订单已取消')
      return true
    } catch {
      return false
    } finally {
      canceling.value = null
    }
  }

  return { canceling, confirmAndCancel }
}
