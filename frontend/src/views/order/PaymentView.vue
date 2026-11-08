<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { OrderResponse, ScheduleDetail, SeatMapResponse } from '@/types/api'
import { ApiError } from '@/api/request'
import { getOrder } from '@/api/orders'
import { payOrder } from '@/api/payment'
import { useScheduleCacheStore } from '@/stores/scheduleCache'
import { formatDateTime, formatMoney, seatLabel } from '@/utils/format'
import { orderStatusMeta } from '@/utils/status'
import CountdownTimer from '@/components/common/CountdownTimer.vue'
import OrderStatusTag from '@/components/common/OrderStatusTag.vue'
import PageLoading from '@/components/common/PageLoading.vue'
import PageError from '@/components/common/PageError.vue'

const route = useRoute()
const router = useRouter()
const cache = useScheduleCacheStore()

const orderNo = computed(() => String(route.params.orderNo))

const order = ref<OrderResponse | null>(null)
const schedule = ref<ScheduleDetail | null>(null)
const seatMap = ref<SeatMapResponse | null>(null)
const loading = ref(true)
const error = ref<ApiError | null>(null)
const paying = ref(false)
const confirming = ref(false)
const expired = ref(false)

let pollTimer: number | null = null
let pollCount = 0
let failCount = 0

const statusMeta = computed(() =>
  order.value ? orderStatusMeta(order.value.status) : null,
)

const seatText = computed(() => {
  const ids = order.value?.seatIds ?? []
  if (!ids.length) return '—'

  const byId = new Map(
    (seatMap.value?.seats ?? []).map((seat) => [seat.seatId, seat]),
  )

  return ids
    .map((id) => {
      const seat = byId.get(id)
      return seat ? seatLabel(seat.rowNo, seat.colNo) : `座位 ${id}`
    })
    .join('、')
})

async function loadOrder(silent = false): Promise<void> {
  const data = await getOrder(orderNo.value, silent)
  order.value = data

  if (data.scheduleId) {
    const [scheduleResult, seatResult] = await Promise.allSettled([
      cache.fetchSchedule(data.scheduleId),
      cache.fetchSeatMap(data.scheduleId),
    ])
    schedule.value =
      scheduleResult.status === 'fulfilled' ? scheduleResult.value : null
    seatMap.value = seatResult.status === 'fulfilled' ? seatResult.value : null
  }
}

async function initialLoad(): Promise<void> {
  loading.value = true
  error.value = null

  try {
    await loadOrder()
  } catch (e) {
    error.value =
      e instanceof ApiError ? e : new ApiError(500, '加载失败，请稍后重试')
  } finally {
    loading.value = false
  }
}

function stopPolling(): void {
  if (pollTimer !== null) {
    window.clearTimeout(pollTimer)
    pollTimer = null
  }
}

function startPolling(): void {
  stopPolling()
  confirming.value = true
  pollCount = 0
  failCount = 0

  const tick = async (): Promise<void> => {
    pollCount += 1

    try {
      const latest = await getOrder(orderNo.value, true)
      failCount = 0
      order.value = latest

      // PAID_UNSETTLED 是支付已到账、扣款还没完成的中间态，继续轮询等它变 PAID。
      if (
        latest.status !== 'PENDING_PAYMENT' &&
        latest.status !== 'PAID_UNSETTLED'
      ) {
        confirming.value = false
        if (latest.status === 'PAID') ElMessage.success('支付成功')
        return
      }
    } catch {
      failCount += 1
      if (failCount >= 3) {
        confirming.value = false
        ElMessage.warning('支付结果确认失败，请刷新页面查看')
        return
      }
    }

    if (pollCount >= 15) {
      confirming.value = false
      ElMessage.info('支付结果确认中，请稍后刷新')
      return
    }

    pollTimer = window.setTimeout(() => void tick(), 1000)
  }

  pollTimer = window.setTimeout(() => void tick(), 1000)
}

async function pay(): Promise<void> {
  if (!order.value || order.value.status !== 'PENDING_PAYMENT') return
  if (expired.value || paying.value || confirming.value) return

  try {
    await ElMessageBox.confirm(
      '这是模拟支付，不会产生真实扣款。确认支付？',
      '模拟支付',
      {
        confirmButtonText: '确认支付',
        cancelButtonText: '取消',
        type: 'warning',
      },
    )
  } catch {
    return
  }

  paying.value = true

  try {
    await payOrder({ orderNo: orderNo.value, channel: 'MOCK' })
    ElMessage.success('支付请求已受理，正在确认结果…')
    startPolling()
  } catch {
    // 失败原因已由拦截器提示；订单状态可能已变化，刷新一次
    await loadOrder(true).catch(() => undefined)
  } finally {
    paying.value = false
  }
}

function onExpire(): void {
  if (order.value?.status !== 'PENDING_PAYMENT') return
  expired.value = true
  stopPolling()
  confirming.value = false
  // 后端延迟关单需要一点时间
  window.setTimeout(() => {
    void loadOrder(true).catch(() => undefined)
  }, 3000)
}

onMounted(initialLoad)
onBeforeUnmount(stopPolling)
</script>

<template>
  <div class="tc-container payment-page">
    <PageLoading v-if="loading" variant="detail" :rows="6" />

    <template v-else-if="error">
      <PageError
        v-if="error.code !== 403 && error.code !== 404"
        :message="error.message"
        @retry="initialLoad"
      />
      <div v-else class="state-panel">
        <h2>{{ error.code === 403 ? '无权查看该订单' : '订单不存在' }}</h2>
        <p>{{ error.message }}</p>
        <el-button type="primary" plain @click="router.push('/orders')">
          返回我的订单
        </el-button>
      </div>
    </template>

    <template v-else-if="order">
      <header class="page-head">
        <div>
          <h1>{{ statusMeta?.label }}</h1>
          <p v-if="statusMeta?.hint">{{ statusMeta.hint }}</p>
        </div>
        <OrderStatusTag :status="order.status" />
      </header>

      <section class="pay-card tc-card">
        <div class="amount-block">
          <span class="amount-label">应付金额</span>
          <span class="amount-value">{{ formatMoney(order.totalAmount) }}</span>
        </div>

        <dl class="info-list">
          <div>
            <dt>订单号</dt>
            <dd>{{ order.orderNo }}</dd>
          </div>
          <div>
            <dt>影片</dt>
            <dd>{{ schedule?.movieTitle || '场次信息不可用' }}</dd>
          </div>
          <div>
            <dt>场次</dt>
            <dd>
              {{ schedule ? formatDateTime(schedule.startTime) : '—' }}
              <template v-if="schedule"> · {{ schedule.hallName }}</template>
            </dd>
          </div>
          <div>
            <dt>影院</dt>
            <dd>{{ schedule?.cinemaName || '—' }}</dd>
          </div>
          <div>
            <dt>座位</dt>
            <dd>{{ seatText }}</dd>
          </div>
          <div>
            <dt>下单时间</dt>
            <dd>{{ formatDateTime(order.createdAt) }}</dd>
          </div>
        </dl>

        <div v-if="order.status === 'PENDING_PAYMENT'" class="pending-block">
          <div v-if="!expired" class="countdown-line">
            <span>剩余支付时间</span>
            <CountdownTimer
              :expire-at="order.expireAt"
              prefix=""
              @expire="onExpire"
            />
          </div>
          <el-alert
            v-else
            title="订单已超时，系统正在关闭，请勿支付"
            type="info"
            :closable="false"
            show-icon
          />

          <el-button
            type="primary"
            size="large"
            class="pay-button"
            :loading="paying || confirming"
            :disabled="expired || confirming"
            @click="pay"
          >
            {{ confirming ? '正在确认支付结果…' : expired ? '订单已超时' : '立即支付' }}
          </el-button>

          <p class="pay-note">模拟支付 · 不会产生真实扣款</p>
        </div>

        <div v-else-if="order.status === 'PAID_UNSETTLED'" class="pending-block">
          <el-alert
            title="支付已到账，正在完成结算，请稍候…"
            type="success"
            :closable="false"
            show-icon
          />
        </div>

        <div v-else-if="order.status === 'PAID'" class="paid-block">
          <div class="success-mark" aria-hidden="true">✓</div>
          <p class="success-text">支付成功，祝您观影愉快</p>
          <div class="actions">
            <el-button @click="router.push('/')">返回首页</el-button>
            <el-button type="primary" @click="router.push(`/orders/${order.orderNo}`)">
              查看订单
            </el-button>
          </div>
        </div>

        <div v-else class="actions">
          <el-button type="primary" plain @click="router.push('/orders')">
            返回我的订单
          </el-button>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.payment-page {
  max-width: 760px;
}

.page-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 20px;
}

.page-head h1 {
  font-size: clamp(24px, 3vw, 32px);
  letter-spacing: -0.02em;
}

.page-head p {
  color: var(--tc-ink-3);
  margin-top: 4px;
}

.pay-card {
  padding: 24px;
}

.amount-block {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  padding-bottom: 20px;
  margin-bottom: 20px;
  border-bottom: 1px dashed var(--tc-line);
}

.amount-label {
  color: var(--tc-ink-2);
}

.amount-value {
  font-size: 34px;
  font-weight: 800;
  color: var(--tc-brand-dark);
  font-variant-numeric: tabular-nums;
}

.info-list {
  display: grid;
  gap: 12px;
  margin: 0;
}

.info-list > div {
  display: flex;
  gap: 16px;
}

.info-list dt {
  flex: 0 0 84px;
  color: var(--tc-ink-3);
  font-size: 13px;
}

.info-list dd {
  margin: 0;
  color: var(--tc-ink-2);
  word-break: break-all;
}

.pending-block {
  margin-top: 24px;
  display: grid;
  gap: 14px;
}

.countdown-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--tc-ink-2);
}

.pay-button {
  width: 100%;
}

.pay-note {
  text-align: center;
  color: var(--tc-ink-3);
  font-size: 12px;
}

.paid-block {
  margin-top: 24px;
  display: grid;
  justify-items: center;
  gap: 12px;
}

.success-mark {
  width: 56px;
  height: 56px;
  display: grid;
  place-items: center;
  border-radius: 50%;
  background: var(--tc-brand-soft);
  color: var(--tc-success);
  font-size: 28px;
  font-weight: 800;
}

.success-text {
  font-size: 16px;
  font-weight: 600;
}

.actions {
  display: flex;
  gap: 12px;
  margin-top: 20px;
}

.state-panel {
  padding: 64px 24px;
  text-align: center;
  display: grid;
  justify-items: center;
  gap: 12px;
}

.state-panel p {
  color: var(--tc-ink-3);
}

@media (max-width: 640px) {
  .pay-card {
    padding: 18px;
  }

  .info-list > div {
    flex-direction: column;
    gap: 2px;
  }

  .actions {
    flex-direction: column;
  }

  .actions :deep(.el-button) {
    width: 100%;
  }
}
</style>
