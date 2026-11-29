<script setup lang="ts">
import { computed, watch } from 'vue'
import { useRouter } from 'vue-router'
import { Refresh } from '@element-plus/icons-vue'
import { getMyTickets } from '@/api/tickets'
import { useAsync } from '@/composables/useAsync'
import { useTicketView } from '@/composables/useTicketView'
import TicketCard from '@/components/ticket/TicketCard.vue'
import EmptyState from '@/components/common/EmptyState.vue'
import PageError from '@/components/common/PageError.vue'
import PageLoading from '@/components/common/PageLoading.vue'

const router = useRouter()
const { data, loading, error, refresh } = useAsync(getMyTickets)
const { views, loading: building, build } = useTicketView()

watch(
  data,
  (tickets) => {
    if (tickets) void build(tickets)
  },
  { immediate: true },
)

/** 列表请求与场次/座位组装任一进行中，都视为加载中，避免闪现空态。 */
const isLoading = computed(() => loading.value || building.value)
const total = computed(() => views.value.length)
</script>

<template>
  <div class="tc-container">
    <header class="page-head">
      <div>
        <h1>我的票夹</h1>
        <p v-if="!isLoading && !error">共 {{ total }} 张电子票</p>
      </div>
      <el-button :icon="Refresh" :loading="loading" @click="refresh">
        刷新
      </el-button>
    </header>

    <PageLoading v-if="isLoading" variant="detail" :rows="4" />

    <PageError v-else-if="error" :message="error.message" @retry="refresh" />

    <EmptyState
      v-else-if="!views.length"
      description="还没有电子票，支付成功后会在这里生成"
      action-text="去看看电影"
      @action="router.push('/')"
    />

    <div v-else class="ticket-grid">
      <TicketCard
        v-for="item in views"
        :key="item.ticket.ticketNo"
        :view="item"
      />
    </div>
  </div>
</template>

<style scoped>
.page-head {
  display: flex;
  align-items: flex-end;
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

.ticket-grid {
  display: grid;
  gap: 16px;
}
</style>
