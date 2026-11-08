<script setup lang="ts">
import AppHeader from '@/components/common/AppHeader.vue'
import AppFooter from '@/components/common/AppFooter.vue'
</script>

<template>
  <AppHeader />
  <main class="tc-page">
    <router-view />
  </main>
  <AppFooter />
</template>
