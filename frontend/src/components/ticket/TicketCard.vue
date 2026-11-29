<script setup lang="ts">
import { onMounted, ref } from 'vue'
import QRCode from 'qrcode'
import type { TicketStatus } from '@/types/api'
import type { TicketView } from '@/types/view'
import { formatDateTime, formatMoney } from '@/utils/format'

const props = defineProps<{ view: TicketView }>()

const qrDataUrl = ref('')

const STATUS_LABEL: Record<TicketStatus, string> = {
  VALID: '待使用',
  USED: '已使用',
  REFUNDED: '已退票',
}

onMounted(async () => {
  try {
    qrDataUrl.value = await QRCode.toDataURL(props.view.ticket.ticketNo, {
      width: 160,
      margin: 1,
    })
  } catch {
    qrDataUrl.value = ''
  }
})
</script>

<template>
  <article class="ticket-card">
    <div class="ticket-main">
      <div class="ticket-head">
        <h3>{{ view.schedule?.movieTitle || '场次信息不可用' }}</h3>
        <span class="ticket-status">{{ STATUS_LABEL[view.ticket.status] }}</span>
      </div>

      <p v-if="view.schedule" class="meta">
        {{ formatDateTime(view.schedule.startTime) }} ·
        {{ view.schedule.cinemaName || '影院信息不可用' }} ·
        {{ view.schedule.hallName }}
      </p>
      <p v-else class="meta is-error">场次信息加载失败</p>

      <dl class="ticket-info">
        <div>
          <dt>座位</dt>
          <dd>{{ view.seatLabel }}</dd>
        </div>
        <div>
          <dt>票号</dt>
          <dd class="ticket-no">{{ view.ticket.ticketNo }}</dd>
        </div>
        <div>
          <dt>票价</dt>
          <dd>{{ formatMoney(view.ticket.price) }}</dd>
        </div>
      </dl>
    </div>

    <div class="ticket-qr">
      <img v-if="qrDataUrl" :src="qrDataUrl" alt="电子票二维码" />
      <span v-else class="qr-placeholder">二维码生成失败</span>
    </div>
  </article>
</template>

<style scoped>
.ticket-card {
  display: flex;
  gap: 20px;
  justify-content: space-between;
  padding: 20px;
  background: var(--tc-surface);
  border: 1px solid var(--tc-line);
  border-radius: var(--tc-radius);
  box-shadow: var(--tc-shadow-sm);
}

.ticket-main {
  min-width: 0;
}

.ticket-head {
  display: flex;
  align-items: center;
  gap: 12px;
}

.ticket-head h3 {
  font-size: 18px;
  font-weight: 700;
}

.ticket-status {
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--tc-brand);
  color: #14161a;
  font-size: 12px;
  font-weight: 700;
}

.meta {
  margin-top: 8px;
  color: var(--tc-ink-3);
  font-size: 13px;
}

.meta.is-error {
  color: var(--tc-danger);
}

.ticket-info {
  display: grid;
  gap: 8px;
  margin: 16px 0 0;
}

.ticket-info > div {
  display: flex;
  gap: 12px;
  font-size: 14px;
}

.ticket-info dt {
  flex: 0 0 56px;
  color: var(--tc-ink-3);
}

.ticket-info dd {
  margin: 0;
  color: var(--tc-ink-2);
}

.ticket-no {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  word-break: break-all;
}

.ticket-qr {
  flex: 0 0 160px;
  display: grid;
  place-items: center;
}

.ticket-qr img {
  width: 160px;
  height: 160px;
}

.qr-placeholder {
  color: var(--tc-ink-3);
  font-size: 12px;
}

@media (max-width: 640px) {
  .ticket-card {
    flex-direction: column-reverse;
  }

  .ticket-qr {
    flex-basis: auto;
  }
}
</style>
