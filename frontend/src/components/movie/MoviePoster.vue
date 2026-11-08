<script setup lang="ts">
import { computed } from 'vue'

const props = withDefaults(
  defineProps<{
    id: number
    title: string
    rating?: number | null
    variant?: 'card' | 'hero'
  }>(),
  {
    rating: null,
    variant: 'card',
  },
)

// 后端没有海报字段，用影片 id 选一个稳定的渐变色，避免每次刷新都变
const PALETTES: ReadonlyArray<readonly [string, string]> = [
  ['#1b2a4a', '#3f6fb5'],
  ['#3b1f2b', '#b5476b'],
  ['#1f3b33', '#3f9c78'],
  ['#3a2a12', '#c98a2e'],
  ['#241f3f', '#7b63d6'],
  ['#16333d', '#3e93a8'],
]

const palette = computed(() => PALETTES[props.id % PALETTES.length]!)
const style = computed(() => ({
  background: `linear-gradient(145deg, ${palette.value[0]}, ${palette.value[1]})`,
}))
const initial = computed(() => props.title.slice(0, 1))
</script>

<template>
  <div class="poster" :class="`is-${variant}`" :style="style">
    <div class="ring ring-1" aria-hidden="true" />
    <div class="ring ring-2" aria-hidden="true" />

    <div class="poster-content">
      <span class="poster-initial">{{ initial }}</span>
      <span class="poster-title">{{ title }}</span>
    </div>

    <div v-if="rating" class="poster-rating">{{ Number(rating).toFixed(1) }}</div>
  </div>
</template>

<style scoped>
.poster {
  position: relative;
  display: flex;
  align-items: flex-end;
  overflow: hidden;
  color: #fff;
  isolation: isolate;
}

.poster.is-card {
  aspect-ratio: 2 / 3;
  border-radius: 12px 12px 0 0;
}

.poster.is-hero {
  width: 100%;
  aspect-ratio: 2 / 3;
  border-radius: var(--tc-radius-lg);
  box-shadow: var(--tc-shadow-lg);
}

.ring {
  position: absolute;
  border: 1px solid rgba(255, 255, 255, 0.14);
  border-radius: 50%;
  z-index: -1;
}

.ring-1 {
  width: 70%;
  aspect-ratio: 1;
  top: -18%;
  right: -22%;
}

.ring-2 {
  width: 90%;
  aspect-ratio: 1;
  bottom: -30%;
  left: -35%;
}

.poster-content {
  padding: 16px;
  display: grid;
  gap: 2px;
  text-shadow: 0 1px 8px rgba(0, 0, 0, 0.35);
}

.poster-initial {
  font-size: 34px;
  font-weight: 800;
  opacity: 0.9;
  line-height: 1;
  margin-bottom: 6px;
}

.poster-title {
  font-size: 16px;
  font-weight: 600;
  letter-spacing: 0.02em;
}

.poster-rating {
  position: absolute;
  top: 10px;
  right: 10px;
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(20, 22, 26, 0.55);
  backdrop-filter: blur(6px);
  color: #ffd28a;
  font-size: 13px;
  font-weight: 700;
}

.is-hero .poster-initial {
  font-size: 64px;
}

.is-hero .poster-title {
  font-size: 22px;
}
</style>
