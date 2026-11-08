<script setup lang="ts">
import { useRouter } from 'vue-router'

const router = useRouter()
</script>

<template>
  <div class="tc-container not-found">
    <p class="code">404</p>
    <h1>页面不存在</h1>
    <p class="hint">你访问的地址可能已经失效或被移除。</p>
    <div class="actions">
      <el-button @click="router.back()">返回上一页</el-button>
      <el-button type="primary" @click="router.push('/')">回到首页</el-button>
    </div>
  </div>
</template>

<style scoped>
.not-found {
  padding: 96px 24px;
  text-align: center;
}

.code {
  font-size: clamp(72px, 12vw, 120px);
  font-weight: 800;
  line-height: 1;
  color: var(--tc-brand);
  opacity: 0.35;
}

h1 {
  font-size: 26px;
  margin-top: 8px;
}

.hint {
  color: var(--tc-ink-3);
  margin: 10px 0 24px;
}

.actions {
  display: flex;
  justify-content: center;
  gap: 12px;
}
</style>
