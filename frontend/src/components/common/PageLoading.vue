<script setup lang="ts">
withDefaults(
  defineProps<{
    variant?: 'list' | 'detail' | 'seat'
    rows?: number
  }>(),
  {
    variant: 'list',
    rows: 4,
  },
)
</script>

<template>
  <div class="page-loading" :class="`is-${variant}`">
    <template v-if="variant === 'list'">
      <el-skeleton animated>
        <template #template>
          <div class="grid">
            <div v-for="i in 6" :key="i" class="card">
              <el-skeleton-item variant="image" style="height: 220px" />
              <div class="card-body">
                <el-skeleton-item variant="h3" style="width: 70%" />
                <el-skeleton-item variant="text" style="width: 45%" />
              </div>
            </div>
          </div>
        </template>
      </el-skeleton>
    </template>

    <template v-else-if="variant === 'detail'">
      <el-skeleton animated :rows="rows" />
    </template>

    <template v-else>
      <div class="seat-skeleton">
        <el-skeleton-item variant="text" style="width: 40%; margin: 0 auto 24px" />
        <div class="seat-grid">
          <div v-for="i in 48" :key="i" class="seat-block" />
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
  gap: 20px;
}

.card {
  border: 1px solid var(--tc-line);
  border-radius: var(--tc-radius);
  overflow: hidden;
  background: var(--tc-surface);
}

.card-body {
  padding: 14px;
  display: grid;
  gap: 10px;
}

.seat-skeleton {
  max-width: 640px;
  margin: 0 auto;
}

.seat-grid {
  display: grid;
  grid-template-columns: repeat(8, 1fr);
  gap: 10px;
}

.seat-block {
  height: 34px;
  border-radius: 8px;
  background: linear-gradient(90deg, #eceef1 25%, #f6f7f8 37%, #eceef1 63%);
  background-size: 400% 100%;
  animation: shimmer 1.4s ease infinite;
}

@keyframes shimmer {
  0% {
    background-position: 100% 50%;
  }
  100% {
    background-position: 0 50%;
  }
}
</style>
