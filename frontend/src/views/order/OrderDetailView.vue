<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getOrder } from '@/api/orders'
import { useAsync } from '@/composables/useAsync'
import { useCancelOrder } from '@/composables/useCancelOrder'
import { useOrderView } from '@/composables/useOrderView'
import { formatDateTime, formatMoney, formatTime } from '@/utils/format'
import { orderStatusMeta } from '@/utils/status'
import OrderStatusTag from '@/components/common/OrderStatusTag.vue'
import OrderStatusSteps from '@/components/order/OrderStatusSteps.vue'
import CountdownTimer from '@/components/common/CountdownTimer.vue'
import PageError from '@/components/common/PageError.vue'
import PageLoading from '@/components/common/PageLoading.vue'
import { getOrderTickets } from '@/api/tickets'
import type { TicketResponse } from '@/types/api'
import type { TicketView } from '@/types/view'
import TicketCard from '@/components/ticket/TicketCard.vue'

const route = useRoute()
const router = useRouter()

const orderNo = computed(() => String(route.params.orderNo))

const { data: order, loading, error, refresh } = useAsync(() =>
  getOrder(orderNo.value),
)

const { views, build } = useOrderView()
const { canceling, confirmAndCancel } = useCancelOrder()

watch(
  order,
  (value) => {
    if (value) void build([value])
  },
  { immediate: true },
)

const view = computed(() => views.value[0] ?? null)
const statusMeta = computed(() =>
  order.value ? orderStatusMeta(order.value.status) : null,
)

const tickets = ref<TicketResponse[]>([])

watch(
  order,
  async (value) => {
    if (value?.status === 'COMPLETED') {
      tickets.value = await getOrderTickets(value.orderNo).catch(() => [])
    } else {
      tickets.value = []
    }
  },
  { immediate: true },
)

const ticketViews = computed<TicketView[]>(() => {
  const current = view.value
  return tickets.value.map((ticket) => ({
    ticket,
    schedule: current?.schedule ?? null,
    seatLabel:
      current?.seats.find((seat) => seat.seatId === ticket.seatId)?.label ??
      '座位信息不可用',
  }))
})

const seatText = computed(() =>
  view.value?.seats.length
    ? view.value.seats.map((seat) => seat.label).join('、')
    : '—',
)

function onExpire(): void {
  window.setTimeout(() => void refresh(), 2500)
}

async function onCancel(): Promise<void> {
  if (!order.value) return
  if (await confirmAndCancel(order.value.orderNo)) await refresh()
}
</script>

<template>
  <div class="tc-container detail-page">
    <PageLoading v-if="loading" variant="detail" :rows="6" />

    <template v-else-if="error">
      <PageError
        v-if="error.code !== 403 && error.code !== 404"
        :message="error.message"
        @retry="refresh"
      />
      <div v-else class="state-panel">
        <h2>{{ error.code === 403 ? '无权查看该订单' : '订单不存在' }}</h2>
        <p>{{ error.message }}</p>
        <el-button type="primary" plain @click="router.push('/orders')">
          返回我的订单
        </el-button>
      </div>
    </template>

    <template v-else-if="order && statusMeta">
      <header class="page-head">
        <div>
          <h1>{{ statusMeta.label }}</h1>
          <p>{{ statusMeta.hint }}</p>
        </div>
        <OrderStatusTag :status="order.status" />
      </header>

      <section class="steps-card tc-card">
        <OrderStatusSteps :status="order.status" />
      </section>

      <section class="detail-card tc-card">
        <div class="movie-line">
          <h2>{{ view?.schedule?.movieTitle || '场次信息不可用' }}</h2>
          <span v-if="view?.schedule" class="cinema">
            {{ view.schedule.cinemaName }} · {{ view.schedule.hallName }}
          </span>
        </div>

        <dl class="info-list">
          <div>
            <dt>订单号</dt>
            <dd>{{ order.orderNo }}</dd>
          </div>
          <div>
            <dt>场次</dt>
            <dd>
              <template v-if="view?.schedule">
                {{ formatDateTime(view.schedule.startTime) }}
                （{{ formatTime(view.schedule.startTime) }} -
                {{ formatTime(view.schedule.endTime) }}）
              </template>
              <template v-else>场次信息加载失败</template>
            </dd>
          </div>
          <div>
            <dt>座位</dt>
            <dd>{{ seatText }}</dd>
          </div>
          <div>
            <dt>下单时间</dt>
            <dd>{{ formatDateTime(order.createdAt) }}</dd>
          </div>
          <div>
            <dt>支付截止</dt>
            <dd>{{ formatDateTime(order.expireAt) }}</dd>
          </div>
          <div>
            <dt>订单金额</dt>
            <dd class="amount">{{ formatMoney(order.totalAmount) }}</dd>
          </div>
        </dl>

        <div v-if="order.status === 'PENDING_PAYMENT'" class="pending-actions">
          <div class="countdown-line">
            <span>剩余支付时间</span>
            <CountdownTimer :expire-at="order.expireAt" @expire="onExpire" />
          </div>
          <el-button
            type="primary"
            size="large"
            :disabled="canceling !== null"
            @click="router.push(`/orders/${order.orderNo}/pay`)"
          >
            去支付
          </el-button>
          <el-button
            size="large"
            :loading="canceling === order.orderNo"
            :disabled="canceling !== null"
            @click="onCancel"
          >
            取消订单
          </el-button>
          <p class="note">未支付订单将在倒计时结束后自动取消</p>
        </div>

        <div v-else class="actions">
          <el-button @click="router.push('/orders')">返回我的订单</el-button>
          <el-button type="primary" plain @click="router.push('/')">
            继续选片
          </el-button>
        </div>
      </section>

      <section
        v-if="order.status === 'COMPLETED' && ticketViews.length"
        class="tickets-card tc-card"
      >
        <h2 class="tickets-title">电子票</h2>
        <div class="ticket-grid">
          <TicketCard
            v-for="item in ticketViews"
            :key="item.ticket.ticketNo"
            :view="item"
          />
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.detail-page {
  max-width: 820px;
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

.steps-card {
  padding: 24px 16px;
  margin-bottom: 16px;
}

.detail-card {
  padding: 24px;
}

.movie-line {
  padding-bottom: 18px;
  margin-bottom: 18px;
  border-bottom: 1px dashed var(--tc-line);
}

.movie-line h2 {
  font-size: 20px;
  font-weight: 700;
}

.cinema {
  color: var(--tc-ink-3);
  font-size: 13px;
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

.info-list dd.amount {
  color: var(--tc-brand-dark);
  font-weight: 700;
  font-size: 16px;
}

.pending-actions {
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

.note {
  text-align: center;
  color: var(--tc-ink-3);
  font-size: 12px;
}

.actions {
  display: flex;
  gap: 12px;
  margin-top: 24px;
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
  .detail-card {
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

.tickets-card {
  padding: 24px;
  margin-top: 16px;
}

.tickets-title {
  font-size: 18px;
  font-weight: 700;
  margin-bottom: 16px;
}

.ticket-grid {
  display: grid;
  gap: 16px;
}

@media (max-width: 640px) {
  .tickets-card {
    padding: 18px;
  }
}
</style>
