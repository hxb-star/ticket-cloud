<script setup lang="ts">
import type { ScheduleDetail } from '@/types/api'
import ScheduleItem from './ScheduleItem.vue'

defineProps<{
  dateLabel: string
  weekday: string
  items: ScheduleDetail[]
}>()

defineEmits<{ select: [scheduleId: number] }>()
</script>

<template>
  <section class="date-group">
    <header class="date-header">
      <span class="date">{{ dateLabel }}</span>
      <span class="weekday">{{ weekday }}</span>
      <span class="count">{{ items.length }} 场</span>
    </header>

    <div class="items">
      <ScheduleItem
        v-for="item in items"
        :key="item.scheduleId"
        :detail="item"
        @select="$emit('select', $event)"
      />
    </div>
  </section>
</template>

<style scoped>
.date-group + .date-group {
  margin-top: 28px;
}

.date-header {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin-bottom: 12px;
}

.date {
  font-size: 17px;
  font-weight: 700;
}

.weekday {
  color: var(--tc-ink-2);
  font-size: 14px;
}

.count {
  margin-left: auto;
  color: var(--tc-ink-3);
  font-size: 13px;
}

.items {
  display: grid;
  gap: 10px;
}
</style>
