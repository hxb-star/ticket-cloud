<script setup lang="ts">
withDefaults(
  defineProps<{
    description?: string
    actionText?: string
  }>(),
  {
    description: '这里还没有内容',
    actionText: '',
  },
)

defineEmits<{ action: [] }>()
</script>

<template>
  <div class="empty-state">
    <div class="empty-icon" aria-hidden="true">🎬</div>
    <p class="empty-text">{{ description }}</p>
    <slot />
    <el-button
      v-if="actionText"
      type="primary"
      plain
      class="empty-action"
      @click="$emit('action')"
    >
      {{ actionText }}
    </el-button>
  </div>
</template>

<style scoped>
.empty-state {
  padding: 56px 24px;
  text-align: center;
}

.empty-icon {
  font-size: 40px;
  margin-bottom: 12px;
  opacity: 0.8;
}

.empty-text {
  color: var(--tc-ink-3);
  margin-bottom: 20px;
}

.empty-action {
  margin-top: 8px;
}
</style>
