<script setup lang="ts">
import { computed } from 'vue'
import { formatMoney } from '@/utils/format'
import type { OrderSeatLabel } from '@/types/view'

const props = withDefaults(
  defineProps<{
    selected: OrderSeatLabel[]
    unitPrice: number
    totalCents: number
    disabled?: boolean
    loading?: boolean
  }>(),
  {
    disabled: false,
    loading: false,
  },
)

defineEmits<{ submit: []; clear: [] }>()

const total = computed(() => formatMoney(props.totalCents / 100))
const labels = computed(() => props.selected.map((seat) => seat.label))
</script>

<template>
  <aside class="summary">
    <div class="summary-head">
      <span class="summary-title">已选座位</span>
      <el-button v-if="selected.length" text size="small" @click="$emit('clear')">
        清空
      </el-button>
    </div>

    <div v-if="selected.length" class="seat-tags">
      <el-tag
        v-for="seat in selected"
        :key="seat.seatId"
        type="warning"
        effect="plain"
        round
      >
        {{ seat.label }}
      </el-tag>
    </div>
    <p v-else class="empty-hint">点击座位进行选择（最多 6 个）</p>

    <div class="summary-foot">
      <div class="amount">
        <span class="amount-label">应付</span>
        <span class="amount-value">{{ total }}</span>
      </div>
      <div class="price-hint">
        {{ formatMoney(unitPrice) }} × {{ selected.length }} 张
      </div>
    </div>

    <el-button
      type="primary"
      size="large"
      class="submit"
      :disabled="disabled || selected.length === 0"
      :loading="loading"
      @click="$emit('submit')"
    >
      {{ disabled ? '请先处理待支付订单' : '提交订单' }}
    </el-button>

    <p class="note">提交后请在 15 分钟内完成支付，超时自动取消</p>
    <p v-if="labels.length" class="sr-only">
      已选座位：{{ labels.join('、') }}
    </p>
  </aside>
</template>

<style scoped>
.summary {
  position: sticky;
  top: calc(var(--tc-header-height) + 16px);
  display: grid;
  gap: 14px;
  padding: 20px;
  background: var(--tc-surface);
  border: 1px solid var(--tc-line);
  border-radius: var(--tc-radius);
  box-shadow: var(--tc-shadow-sm);
}

.summary-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.summary-title {
  font-weight: 700;
}

.seat-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.empty-hint {
  color: var(--tc-ink-3);
  font-size: 13px;
  padding: 8px 0 4px;
}

.summary-foot {
  border-top: 1px dashed var(--tc-line);
  padding-top: 14px;
}

.amount {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
}

.amount-label {
  color: var(--tc-ink-2);
  font-size: 14px;
}

.amount-value {
  font-size: 28px;
  font-weight: 800;
  color: var(--tc-brand-dark);
  font-variant-numeric: tabular-nums;
}

.price-hint {
  text-align: right;
  color: var(--tc-ink-3);
  font-size: 12px;
}

.submit {
  width: 100%;
}

.note {
  color: var(--tc-ink-3);
  font-size: 12px;
  text-align: center;
}

.sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip: rect(0 0 0 0);
  white-space: nowrap;
}

@media (max-width: 900px) {
  .summary {
    position: sticky;
    bottom: 0;
    top: auto;
    z-index: 20;
    border-radius: var(--tc-radius) var(--tc-radius) 0 0;
    box-shadow: 0 -8px 24px rgba(20, 22, 26, 0.12);
    padding-bottom: calc(16px + env(safe-area-inset-bottom));
  }

  .seat-tags {
    display: none;
  }

  .empty-hint {
    display: none;
  }

  .summary-head {
    display: none;
  }

  .summary-foot {
    border-top: none;
    padding-top: 0;
    display: flex;
    align-items: baseline;
    justify-content: space-between;
  }

  .price-hint,
  .note {
    display: none;
  }
}
</style>
