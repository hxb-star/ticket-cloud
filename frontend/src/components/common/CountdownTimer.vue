<script setup lang="ts">
import { useCountdown } from '@/composables/useCountdown'

const props = withDefaults(
  defineProps<{
    expireAt?: string | null
    prefix?: string
    compact?: boolean
  }>(),
  {
    expireAt: null,
    prefix: '',
    compact: false,
  },
)

const emit = defineEmits<{ expire: [] }>()

const { text, urgent, expired } = useCountdown(
  () => props.expireAt,
  () => emit('expire'),
)
</script>

<template>
  <span
    class="countdown"
    :class="{ 'is-urgent': urgent, 'is-expired': expired, 'is-compact': compact }"
  >
    {{ prefix }}{{ text }}
  </span>
</template>

<style scoped>
.countdown {
  font-variant-numeric: tabular-nums;
  font-weight: 600;
  color: var(--tc-ink-2);
}

.countdown.is-compact {
  font-size: 13px;
}

.countdown.is-urgent {
  color: var(--tc-danger);
}

.countdown.is-expired {
  color: var(--tc-ink-3);
}
</style>
