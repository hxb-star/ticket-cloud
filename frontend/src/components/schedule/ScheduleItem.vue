<script setup lang="ts">
import type { ScheduleDetail } from '@/types/api'
import { formatMoney, formatTime } from '@/utils/format'

defineProps<{ detail: ScheduleDetail }>()
defineEmits<{ select: [scheduleId: number] }>()
</script>

<template>
  <div class="schedule-item">
    <div class="time-block">
      <span class="start">{{ formatTime(detail.startTime) }}</span>
      <span class="end">{{ formatTime(detail.endTime) }} 散场</span>
    </div>

    <div class="info-block">
      <span class="hall">{{ detail.hallName }}</span>
      <span v-if="detail.cinemaName" class="cinema">{{ detail.cinemaName }}</span>
    </div>

    <div class="price-block">
      <span class="price tc-price">{{ formatMoney(detail.price) }}</span>
    </div>

    <el-button type="primary" plain @click="$emit('select', detail.scheduleId)">
      选座购票
    </el-button>
  </div>
</template>

<style scoped>
.schedule-item {
  display: grid;
  grid-template-columns: 110px 1fr auto auto;
  align-items: center;
  gap: 20px;
  padding: 16px 18px;
  border: 1px solid var(--tc-line);
  border-radius: var(--tc-radius);
  background: var(--tc-surface);
}

.time-block {
  display: grid;
  gap: 2px;
}

.start {
  font-size: 20px;
  font-weight: 700;
  letter-spacing: -0.01em;
}

.end {
  font-size: 12px;
  color: var(--tc-ink-3);
}

.info-block {
  display: grid;
  gap: 2px;
  min-width: 0;
}

.hall {
  font-size: 14px;
  font-weight: 600;
}

.cinema {
  font-size: 12px;
  color: var(--tc-ink-3);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.price-block {
  text-align: right;
}

@media (max-width: 640px) {
  .schedule-item {
    grid-template-columns: 1fr auto;
    gap: 10px 12px;
  }

  .time-block {
    grid-column: 1 / 2;
  }

  .price-block {
    grid-column: 2 / 3;
    grid-row: 1;
  }

  .info-block {
    grid-column: 1 / 2;
  }

  .schedule-item > .el-button {
    grid-column: 1 / -1;
    width: 100%;
  }
}
</style>
