<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Refresh } from '@element-plus/icons-vue'
import type { OrderStatus } from '@/types/api'
import { listMyOrders } from '@/api/orders'
import { useAsync } from '@/composables/useAsync'
import { useCancelOrder } from '@/composables/useCancelOrder'
import { useOrderView } from '@/composables/useOrderView'
import OrderCard from '@/components/order/OrderCard.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import PageError from '@/components/common/PageError.vue'
import PageLoading from '@/components/common/PageLoading.vue'

const router = useRouter()

const { data, loading, error, refresh } = useAsync(listMyOrders)
const { views, build } = useOrderView()
const { canceling, confirmAndCancel } = useCancelOrder()

watch(
  data,
  (orders) => {
    if (orders) void build(orders)
  },
  { immediate: true },
)

const tabs: Array<{ label: string; value: 'ALL' | OrderStatus }> = [
  { label: '全部', value: 'ALL' },
  { label: '待支付', value: 'PENDING_PAYMENT' },
  { label: '已支付', value: 'PAID' },
  { label: '已完成', value: 'COMPLETED' },
  { label: '已取消', value: 'CANCELLED' },
]

const activeTab = ref<'ALL' | OrderStatus>('ALL')

const filtered = computed(() =>
  views.value.filter(
    (view) => activeTab.value === 'ALL' || view.order.status === activeTab.value,
  ),
)

const total = computed(() => views.value.length)

function onExpire(): void {
  // 后端延迟关单有延迟，稍后再拉一次
  window.setTimeout(() => void refresh(), 2500)
}

async function onCancel(orderNo: string): Promise<void> {
  if (await confirmAndCancel(orderNo)) await refresh()
}
</script>

<template>
  <div class="tc-container">
    <header class="page-head">
      <div>
        <h1>我的订单</h1>
        <p v-if="!loading && !error">共 {{ total }} 笔订单</p>
      </div>
      <el-button :icon="Refresh" :loading="loading" @click="refresh">
        刷新
      </el-button>
    </header>

    <div class="tabs">
      <button
        v-for="tab in tabs"
        :key="tab.value"
        type="button"
        class="tab"
        :class="{ 'is-active': activeTab === tab.value }"
        @click="activeTab = tab.value"
      >
        {{ tab.label }}
      </button>
    </div>

    <PageLoading v-if="loading && !views.length" variant="list" />

    <PageError v-else-if="error" :message="error.message" @retry="refresh" />

    <template v-else>
      <div v-if="filtered.length" class="order-list">
        <OrderCard
          v-for="view in filtered"
          :key="view.order.orderNo"
          :view="view"
          :canceling="canceling === view.order.orderNo"
          @expire="onExpire"
          @cancel="onCancel"
        />
      </div>

      <EmptyState
        v-else-if="views.length"
        description="该状态下还没有订单"
        action-text="查看全部"
        @action="activeTab = 'ALL'"
      />

      <EmptyState
        v-else
        description="还没有订单，去看电影吧"
        action-text="去选片"
        @action="router.push('/')"
      />
    </template>
  </div>
</template>

<style scoped>
.page-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 18px;
}

.page-head h1 {
  font-size: clamp(24px, 3vw, 32px);
  letter-spacing: -0.02em;
}

.page-head p {
  color: var(--tc-ink-3);
  font-size: 13px;
  margin-top: 4px;
}

.tabs {
  display: flex;
  gap: 6px;
  margin-bottom: 20px;
  overflow-x: auto;
  padding-bottom: 2px;
}

.tab {
  flex: 0 0 auto;
  padding: 7px 16px;
  border: 1px solid var(--tc-line);
  border-radius: 999px;
  background: var(--tc-surface);
  color: var(--tc-ink-2);
  font-size: 13px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.tab:hover {
  border-color: var(--tc-brand);
  color: var(--tc-brand-dark);
}

.tab.is-active {
  background: var(--tc-brand);
  border-color: var(--tc-brand);
  color: #14161a;
  font-weight: 600;
}

.order-list {
  display: grid;
  gap: 16px;
}
</style>
