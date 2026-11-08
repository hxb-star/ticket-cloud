<script setup lang="ts">
import { computed } from 'vue'
import { orderStatusMeta } from '@/utils/status'

const props = defineProps<{ status: string }>()

const meta = computed(() => orderStatusMeta(props.status))
</script>

<template>
  <el-tag :type="meta.type" effect="light" round>
    {{ meta.label }}
  </el-tag>
</template>
