<script setup lang="ts">
import { onMounted, onUnmounted } from 'vue'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()

// request.ts 在收到 401 时发这个事件，让 store 清空内存状态。
const onUnauthorized = () => auth.clearSession()

onMounted(() => window.addEventListener('tc:unauthorized', onUnauthorized))
onUnmounted(() => window.removeEventListener('tc:unauthorized', onUnauthorized))
</script>

<template>
  <router-view />
</template>
