<script setup lang="ts">
import { computed } from 'vue'
import type { OrderView } from '@/types/view'
import { formatDateTime, formatMoney } from '@/utils/format'
import OrderStatusTag from '@/components/common/OrderStatusTag.vue'
import CountdownTimer from '@/components/common/CountdownTimer.vue'

const props = defineProps<{ view: OrderView; canceling?: boolean }>()

const emit = defineEmits<{ expire: []; cancel: [orderNo: string] }>()

const isPending = computed(() => props.view.order.status === 'PENDING_PAYMENT')

const title = computed(
  () => props.view.schedule?.movieTitle || `订单 ${props.view.order.orderNo}`,
)

const seatText = computed(() =>
  props.view.seats.length
    ? props.view.seats.map((seat) => seat.label).join('、')
    : '座位信息不可用',
)

const amountLabel = computed(() => {
  switch (props.view.order.status) {
    case 'PENDING_PAYMENT':
      return '应付金额'
    case 'PAID_UNSETTLED':
    case 'PAID':
    case 'COMPLETED':
      return '实付金额'
    case 'REFUNDED':
      return '退款金额'
    default:
      return '订单金额'
  }
})
</script>

<template>
  <article class="order-card">
    <header class="order-head">
      <div class="head-main">
        <h3 class="title">{{ title }}</h3>
        <span class="order-no">订单号 {{ view.order.orderNo }}</span>
      </div>
      <OrderStatusTag :status="view.order.status" />
    </header>

    <div class="order-body">
      <div class="info-row">
        <span class="label">场次</span>
        <span v-if="view.schedule" class="value">
          {{ formatDateTime(view.schedule.startTime) }} ·
          {{ view.schedule.cinemaName || '影院信息不可用' }} ·
          {{ view.schedule.hallName }}
        </span>
        <span v-else class="value is-error">
          {{ view.scheduleError ? '场次信息加载失败' : '场次信息不可用' }}
        </span>
      </div>

      <div class="info-row">
        <span class="label">座位</span>
        <span class="value">{{ seatText }}</span>
      </div>

      <div v-if="isPending" class="countdown-row">
        <span class="label">剩余支付时间</span>
        <CountdownTimer
          :expire-at="view.order.expireAt"
          prefix=""
          compact
          @expire="emit('expire')"
        />
      </div>
    </div>

    <footer class="order-foot">
      <div class="amount">
        <span class="amount-label">{{ amountLabel }}</span>
        <span class="amount-value">{{ formatMoney(view.order.totalAmount) }}</span>
      </div>

      <div class="actions">
        <router-link :to="`/orders/${view.order.orderNo}`">
          <el-button>查看详情</el-button>
        </router-link>
        <el-button
          v-if="isPending"
          :loading="canceling"
          :disabled="canceling"
          @click="emit('cancel', view.order.orderNo)"
        >
          取消订单
        </el-button>
        <router-link v-if="isPending" :to="`/orders/${view.order.orderNo}/pay`">
          <el-button type="primary">去支付</el-button>
        </router-link>
      </div>
    </footer>
  </article>
</template>

<style scoped>
.order-card {
  background: var(--tc-surface);
  border: 1px solid var(--tc-line);
  border-radius: var(--tc-radius);
  box-shadow: var(--tc-shadow-sm);
  padding: 18px 20px;
}

.order-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--tc-line);
}

.title {
  font-size: 17px;
  font-weight: 700;
}

.order-no {
  color: var(--tc-ink-3);
  font-size: 12px;
}

.order-body {
  display: grid;
  gap: 8px;
  padding: 14px 0;
}

.info-row {
  display: flex;
  gap: 12px;
  font-size: 14px;
}

.label {
  flex: 0 0 88px;
  color: var(--tc-ink-3);
}

.value {
  color: var(--tc-ink-2);
  min-width: 0;
}

.value.is-error {
  color: var(--tc-danger);
}

.countdown-row {
  display: flex;
  gap: 12px;
  font-size: 14px;
  align-items: center;
}

.order-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding-top: 14px;
  border-top: 1px dashed var(--tc-line);
}

.amount {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.amount-label {
  color: var(--tc-ink-3);
  font-size: 13px;
}

.amount-value {
  font-size: 20px;
  font-weight: 800;
  color: var(--tc-brand-dark);
  font-variant-numeric: tabular-nums;
}

.actions {
  display: flex;
  gap: 10px;
}

@media (max-width: 640px) {
  .order-card {
    padding: 16px;
  }

  .label {
    flex-basis: 72px;
  }

  .order-foot {
    flex-direction: column;
    align-items: stretch;
  }

  .actions {
    justify-content: flex-end;
  }

  .actions > a,
  .actions > .el-button {
    flex: 1;
  }

  .actions :deep(.el-button) {
    width: 100%;
  }
}
</style>
