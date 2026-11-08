<script setup lang="ts">
import type { SeatView } from '@/types/api'
import type { SeatCell } from '@/types/view'
import { SEAT_STATUS_META } from '@/utils/status'

const props = defineProps<{
  grid: SeatCell[][]
  cols: number
  selectedIds: number[]
}>()

const emit = defineEmits<{ toggle: [seat: SeatView] }>()

function isSelected(seat: SeatView): boolean {
  return props.selectedIds.includes(seat.seatId)
}

function seatClass(seat: SeatView): Record<string, boolean> {
  return {
    'is-selected': isSelected(seat),
    'is-locked': seat.status === 1,
    'is-sold': seat.status === 2,
  }
}

function seatAria(seat: SeatView): string {
  const status = SEAT_STATUS_META[seat.status]?.label ?? '不可选'
  const selected = isSelected(seat) ? '，已选中' : ''
  return `${seat.rowNo}排${seat.colNo}座，${status}${selected}`
}
</script>

<template>
  <div class="seat-map-scroll">
    <div class="seat-map">
      <div class="screen">
        <span>银 幕</span>
      </div>

      <div class="col-labels" aria-hidden="true">
        <span class="row-spacer" />
        <template v-for="col in cols" :key="col">
          <span v-if="col === 5" class="aisle" />
          <span class="col-label">{{ col }}</span>
        </template>
        <span class="row-spacer" />
      </div>

      <div v-for="(row, index) in grid" :key="index" class="seat-row">
        <span class="row-label">{{ row[0]?.rowNo }}</span>

        <template v-for="cell in row" :key="`${cell.rowNo}-${cell.colNo}`">
          <span v-if="cell.colNo === 5" class="aisle" />

          <button
            v-if="cell.seat"
            type="button"
            class="seat"
            :class="seatClass(cell.seat)"
            :disabled="cell.seat.status !== 0"
            :aria-label="seatAria(cell.seat)"
            :aria-pressed="isSelected(cell.seat)"
            :title="seatAria(cell.seat)"
            @click="emit('toggle', cell.seat)"
          >
            <span class="seat-dot" aria-hidden="true" />
          </button>

          <span v-else class="seat-placeholder" aria-hidden="true" />
        </template>

        <span class="row-label">{{ row[0]?.rowNo }}</span>
      </div>
    </div>
  </div>
</template>

<style scoped>
.seat-map-scroll {
  overflow-x: auto;
  padding: 8px 0 16px;
}

.seat-map {
  --seat-size: 34px;
  min-width: 480px;
  display: grid;
  gap: 10px;
  padding: 8px 4px 4px;
}

.screen {
  width: 62%;
  margin: 0 auto 18px;
  height: 26px;
  display: grid;
  place-items: center;
  border-radius: 0 0 60% 60% / 0 0 100% 100%;
  background: linear-gradient(180deg, #d9dde3, #eef1f4);
  color: var(--tc-ink-3);
  font-size: 11px;
  letter-spacing: 0.3em;
}

.col-labels,
.seat-row {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
}

.col-label {
  width: var(--seat-size);
  text-align: center;
  font-size: 11px;
  color: var(--tc-ink-3);
}

.row-label {
  width: 18px;
  text-align: center;
  font-size: 11px;
  color: var(--tc-ink-3);
}

.row-spacer {
  width: 18px;
  flex: 0 0 18px;
}

.aisle {
  width: 18px;
  flex: 0 0 18px;
}

.seat {
  width: var(--seat-size);
  height: var(--seat-size);
  flex: 0 0 auto;
  display: grid;
  place-items: center;
  padding: 0;
  border: 1px solid transparent;
  border-radius: 8px 8px 6px 6px;
  background: #e8eef7;
  cursor: pointer;
  transition:
    transform 0.12s ease,
    background 0.12s ease,
    box-shadow 0.12s ease;
}

.seat:hover:not(:disabled) {
  background: #d8e4f7;
  transform: translateY(-1px);
}

.seat-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #9db4d6;
}

.seat.is-locked,
.seat.is-sold {
  background: #ececf0;
  cursor: not-allowed;
}

.seat.is-locked .seat-dot,
.seat.is-sold .seat-dot {
  background: #c3c6cc;
}

.seat.is-selected {
  background: var(--tc-brand);
  border-color: var(--tc-brand-dark);
  box-shadow: 0 4px 10px rgba(230, 162, 60, 0.35);
}

.seat.is-selected .seat-dot {
  width: 10px;
  height: 10px;
  background: #fff;
}

.seat-placeholder {
  width: var(--seat-size);
  height: var(--seat-size);
  flex: 0 0 auto;
}

@media (max-width: 640px) {
  .seat-map {
    --seat-size: 30px;
    min-width: 420px;
    gap: 8px;
  }

  .col-labels,
  .seat-row {
    gap: 4px;
  }
}
</style>
