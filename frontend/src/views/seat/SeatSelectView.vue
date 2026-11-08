<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import type {
  OrderResponse,
  ScheduleDetail,
  SeatMapResponse,
  SeatView,
} from '@/types/api'
import { ApiError } from '@/api/request'
import { getSchedule } from '@/api/schedules'
import { getSeatMap } from '@/api/seats'
import { createOrder, listMyOrders } from '@/api/orders'
import { useSeatGrid } from '@/composables/useSeatGrid'
import { formatDateTime, formatMoney } from '@/utils/format'
import SeatMap from '@/components/seat/SeatMap.vue'
import SeatLegend from '@/components/seat/SeatLegend.vue'
import SeatSummaryBar from '@/components/seat/SeatSummaryBar.vue'
import CountdownTimer from '@/components/common/CountdownTimer.vue'
import PageError from '@/components/common/PageError.vue'
import PageLoading from '@/components/common/PageLoading.vue'

const route = useRoute()
const router = useRouter()

const scheduleId = computed(() => Number(route.params.id))

const schedule = ref<ScheduleDetail | null>(null)
const seatMap = ref<SeatMapResponse | null>(null)
const pendingOrders = ref<OrderResponse[]>([])
const loading = ref(true)
const error = ref<ApiError | null>(null)
const submitting = ref(false)

const unitPrice = computed(() => Number(schedule.value?.price ?? 0))

const {
  grid,
  selectedIds,
  selectedSeats,
  totalCents,
  toggle,
  clear,
  pruneUnavailable,
} = useSeatGrid(seatMap, unitPrice)

const pendingOrder = computed(
  () =>
    pendingOrders.value.find((order) => order.status === 'PENDING_PAYMENT') ??
    null,
)

async function loadOrders(): Promise<void> {
  try {
    pendingOrders.value = await listMyOrders()
  } catch {
    // 订单检查失败不阻塞选座，下单时后端仍会兜底
    pendingOrders.value = []
  }
}

async function load(): Promise<void> {
  loading.value = true
  error.value = null

  try {
    const [scheduleDetail, map] = await Promise.all([
      getSchedule(scheduleId.value),
      getSeatMap(scheduleId.value),
    ])
    schedule.value = scheduleDetail
    seatMap.value = map
  } catch (e) {
    error.value =
      e instanceof ApiError ? e : new ApiError(500, '加载失败，请稍后重试')
    loading.value = false
    return
  }

  loading.value = false
  void loadOrders()
}

async function refreshSeats(): Promise<void> {
  seatMap.value = await getSeatMap(scheduleId.value, true)
  pruneUnavailable()
}

function onToggle(seat: SeatView): void {
  const result = toggle(seat)
  if (!result.ok && result.message) {
    ElMessage.warning(result.message)
  }
}

async function goPay(orderNo: string): Promise<void> {
  await router.push(`/orders/${orderNo}/pay`)
}

async function submit(): Promise<void> {
  if (submitting.value) return

  if (pendingOrder.value) {
    void goPay(pendingOrder.value.orderNo)
    return
  }

  if (!selectedIds.value.length) {
    ElMessage.warning('请先选择座位')
    return
  }

  submitting.value = true

  try {
    const order = await createOrder({
      scheduleId: scheduleId.value,
      seatIds: [...selectedIds.value],
    })
    ElMessage.success('下单成功，请在 15 分钟内完成支付')
    await router.replace(`/orders/${order.orderNo}/pay`)
  } catch (e) {
    if (!(e instanceof ApiError)) return

    if (e.code === 409) {
      clear()
      await refreshSeats().catch(() => undefined)
      ElMessage.warning('座位已被占用，已为你刷新座位图')
      return
    }

    if (e.code === 400) {
      const orders = await listMyOrders().catch(() => [] as OrderResponse[])
      pendingOrders.value = orders
      const pending = orders.find((order) => order.status === 'PENDING_PAYMENT')

      if (pending) {
        try {
          await ElMessageBox.confirm(
            '你还有未支付的订单，是否前往支付？',
            '提示',
            {
              confirmButtonText: '去支付',
              cancelButtonText: '留在本页',
              type: 'warning',
            },
          )
          await goPay(pending.orderNo)
        } catch {
          // 用户选择留在本页
        }
      }
    }
  } finally {
    submitting.value = false
  }
}

function onPendingExpire(): void {
  // 后端延迟关单需要一点时间，稍后再刷新订单状态
  window.setTimeout(() => void loadOrders(), 2500)
}

onMounted(load)
</script>

<template>
  <div class="tc-container">
    <PageLoading v-if="loading" variant="seat" />

    <PageError v-else-if="error" :message="error.message" @retry="load" />

    <template v-else-if="schedule && seatMap">
      <section class="schedule-header tc-card">
        <div class="header-main">
          <router-link
            :to="`/movies/${schedule.movieId}`"
            class="movie-title"
          >
            {{ schedule.movieTitle }}
          </router-link>
          <p class="cinema">
            {{ schedule.cinemaName || '影院信息不可用' }}
            <span v-if="schedule.cinemaAddress" class="address">
              · {{ schedule.cinemaAddress }}
            </span>
          </p>
        </div>

        <div class="header-meta">
          <span>{{ formatDateTime(schedule.startTime) }}</span>
          <span class="divider">|</span>
          <span>{{ schedule.hallName }}</span>
          <span class="divider">|</span>
          <span class="tc-price">{{ formatMoney(schedule.price) }}</span>
        </div>
      </section>

      <el-alert
        v-if="pendingOrder"
        class="pending-alert"
        type="warning"
        :closable="false"
        show-icon
      >
        <template #title>
          <div class="pending-title">
            <span>
              你有一笔未支付订单，支付后才能继续选座
              <CountdownTimer
                :expire-at="pendingOrder.expireAt"
                prefix="（剩余 "
                compact
                @expire="onPendingExpire"
              />
              <span v-if="pendingOrder">）</span>
            </span>
            <el-button type="warning" size="small" @click="goPay(pendingOrder.orderNo)">
              去支付
            </el-button>
          </div>
        </template>
      </el-alert>

      <div class="seat-layout">
        <section class="seat-area tc-card">
          <div class="seat-area-head">
            <h2>选择座位</h2>
            <SeatLegend />
          </div>

          <SeatMap
            :grid="grid"
            :cols="seatMap.cols"
            :selected-ids="selectedIds"
            @toggle="onToggle"
          />
        </section>

        <SeatSummaryBar
          :selected="selectedSeats"
          :unit-price="unitPrice"
          :total-cents="totalCents"
          :disabled="!!pendingOrder"
          :loading="submitting"
          @submit="submit"
          @clear="clear"
        />
      </div>
    </template>
  </div>
</template>

<style scoped>
.schedule-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  padding: 18px 22px;
  margin-bottom: 16px;
}

.movie-title {
  font-size: 20px;
  font-weight: 700;
}

.movie-title:hover {
  color: var(--tc-brand-dark);
}

.cinema {
  color: var(--tc-ink-3);
  font-size: 13px;
  margin-top: 2px;
}

.address {
  color: var(--tc-ink-3);
}

.header-meta {
  display: flex;
  align-items: center;
  gap: 10px;
  color: var(--tc-ink-2);
  font-size: 14px;
  white-space: nowrap;
}

.divider {
  color: var(--tc-line);
}

.pending-alert {
  margin-bottom: 16px;
}

.pending-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  width: 100%;
}

.seat-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 300px;
  gap: 20px;
  align-items: start;
}

.seat-area {
  padding: 20px 22px 8px;
}

.seat-area-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 8px;
}

.seat-area-head h2 {
  font-size: 18px;
  font-weight: 700;
}

@media (max-width: 900px) {
  .schedule-header {
    flex-direction: column;
    align-items: flex-start;
    gap: 8px;
  }

  .seat-layout {
    grid-template-columns: 1fr;
  }

  .seat-area-head {
    flex-direction: column;
    align-items: flex-start;
    gap: 10px;
  }
}

@media (max-width: 640px) {
  .header-meta {
    flex-wrap: wrap;
    white-space: normal;
  }

  .pending-title {
    flex-direction: column;
    align-items: flex-start;
    gap: 8px;
  }
}
</style>
