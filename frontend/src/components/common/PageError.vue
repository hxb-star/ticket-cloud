<script setup lang="ts">
withDefaults(
  defineProps<{
    message?: string
    retryText?: string
  }>(),
  {
    message: '加载失败，请稍后重试',
    retryText: '重新加载',
  },
)

defineEmits<{ retry: [] }>()
</script>

<template>
  <div class="page-error">
    <div class="error-icon" aria-hidden="true">⚠️</div>
    <p>{{ message }}</p>
    <el-button type="primary" plain @click="$emit('retry')">
      {{ retryText }}
    </el-button>
    <slot />
  </div>
</template>

<style scoped>
.page-error {
  padding: 56px 24px;
  text-align: center;
  color: var(--tc-ink-2);
}

.error-icon {
  font-size: 36px;
  margin-bottom: 12px;
}

.page-error p {
  margin-bottom: 20px;
}
</style>
