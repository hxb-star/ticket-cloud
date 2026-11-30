<script setup>
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { Calendar, Film, User } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

const menus = computed(() => {
  const items = [
    { path: '/admin/movies', label: '影片管理', perm: 'movie:read', icon: Film },
    { path: '/admin/schedules', label: '排片管理', perm: 'schedule:read', icon: Calendar },
    { path: '/admin/users', label: '用户角色', perm: 'rbac:read', icon: User },
  ]
  return items.filter((item) => auth.can(item.perm))
})

function logout() {
  auth.logout()
  ElMessage.success('已退出登录')
  void router.push('/login')
}
</script>

<template>
  <div class="admin-shell">
    <aside class="admin-sidebar">
      <div class="admin-brand">
        <span class="brand-name">Ticket Cloud</span>
        <span class="brand-sub">管理后台</span>
      </div>
      <el-menu :default-active="route.path" router class="admin-menu">
        <el-menu-item v-for="item in menus" :key="item.path" :index="item.path">
          <el-icon><component :is="item.icon" /></el-icon>
          <span>{{ item.label }}</span>
        </el-menu-item>
      </el-menu>
    </aside>

    <div class="admin-main">
      <header class="admin-header">
        <router-link to="/" class="back-link">返回前台</router-link>
        <div class="admin-user">
          <span class="admin-user-name">{{ auth.displayName }}</span>
          <el-button text @click="logout">退出登录</el-button>
        </div>
      </header>
      <main class="admin-content">
        <router-view />
      </main>
    </div>
  </div>
</template>

<style scoped>
.admin-shell {
  display: flex;
  min-height: 100vh;
  background: var(--tc-bg, #f5f6f8);
}

.admin-sidebar {
  width: 220px;
  flex-shrink: 0;
  background: #14161a;
  color: #fff;
}

.admin-brand {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 24px 20px;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
}

.brand-name {
  font-size: 18px;
  font-weight: 800;
}

.brand-sub {
  font-size: 12px;
  color: rgba(255, 255, 255, 0.55);
}

.admin-menu {
  border-right: none;
  background: transparent;
}

.admin-menu :deep(.el-menu-item) {
  color: rgba(255, 255, 255, 0.72);
}

.admin-menu :deep(.el-menu-item.is-active) {
  color: #fff;
  background: rgba(255, 255, 255, 0.1);
}

.admin-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.admin-header {
  height: 56px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 24px;
  background: #fff;
  border-bottom: 1px solid var(--tc-line, #e5e7eb);
}

.back-link {
  color: var(--tc-brand-dark, #2f6feb);
  font-size: 14px;
}

.admin-user {
  display: flex;
  align-items: center;
  gap: 12px;
}

.admin-user-name {
  font-size: 14px;
  color: var(--tc-ink-2, #4b5563);
}

.admin-content {
  flex: 1;
  padding: 24px;
  overflow: auto;
}
</style>
