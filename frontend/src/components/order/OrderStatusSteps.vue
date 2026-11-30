<script setup>
import { computed } from 'vue'

const props = defineProps({ status: { type: String, required: true } })

const STEP_MAP = {
  PENDING_PAYMENT: 1,
  PAID: 2,
  COMPLETED: 3,
  CANCELLED: 0,
  REFUNDED: 0,
}

const active = computed(() => STEP_MAP[props.status] ?? 0)
const failed = computed(
  () => props.status === 'CANCELLED' || props.status === 'REFUNDED',
)
</script>

<template>
  <el-steps v-if="!failed" :active="active" align-center finish-status="success">
    <el-step title="提交订单" />
    <el-step title="完成支付" />
    <el-step title="出票完成" />
  </el-steps>

  <el-alert
    v-else
    :title="status === 'CANCELLED' ? '订单已取消' : '订单已退款'"
    type="info"
    :closable="false"
    show-icon
  />
</template>
