<script setup>
import { computed } from 'vue'
import { orderStatusMeta } from '@/utils/status'

const props = defineProps({ status: { type: String, required: true } })

const meta = computed(() => orderStatusMeta(props.status))
</script>

<template>
  <el-tag :type="meta.type" effect="light" round>
    {{ meta.label }}
  </el-tag>
</template>
