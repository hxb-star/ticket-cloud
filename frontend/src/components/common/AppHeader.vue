<script setup>
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ArrowDown, Menu } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()
const drawerOpen = ref(false)

const initial = computed(() => (auth.displayName || 'U').slice(0, 1).toUpperCase())

function goLogin() {
  drawerOpen.value = false
  void router.push({ name: 'login', query: { redirect: route.fullPath } })
}

function goRegister() {
  drawerOpen.value = false
  void router.push({ name: 'register' })
}

function handleCommand(command) {
  if (command === 'profile') void router.push('/profile')
  if (command === 'orders') void router.push('/orders')
  if (command === 'tickets') void router.push('/tickets')
  if (command === 'admin') void router.push('/admin')
  if (command === 'logout') {
    auth.logout()
    ElMessage.success('已退出登录')
    void router.push('/')
  }
}

function navigate(path) {
  drawerOpen.value = false
  void router.push(path)
}
</script>

<template>
  <header class="app-header">
    <div class="tc-container header-inner">
      <router-link to="/" class="brand">
        <span class="brand-mark">T</span>
        <span class="brand-name">Ticket Cloud</span>
      </router-link>

      <nav class="desktop-nav">
        <router-link to="/" class="nav-link">正在热映</router-link>
        <router-link v-if="auth.isLoggedIn" to="/orders" class="nav-link">
          我的订单
        </router-link>
        <router-link v-if="auth.isLoggedIn" to="/tickets" class="nav-link">
          我的票夹
        </router-link>
      </nav>

      <div class="header-actions">
        <template v-if="auth.isLoggedIn">
          <el-dropdown trigger="click" @command="handleCommand">
            <button class="user-chip" type="button">
              <span class="avatar">{{ initial }}</span>
              <span class="user-name">{{ auth.displayName }}</span>
              <el-icon class="chevron"><ArrowDown /></el-icon>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="orders">我的订单</el-dropdown-item>
                <el-dropdown-item command="tickets">我的票夹</el-dropdown-item>
                <el-dropdown-item v-if="auth.hasAdminAccess" command="admin">
                  后台管理
                </el-dropdown-item>
                <el-dropdown-item command="profile">个人中心</el-dropdown-item>
                <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </template>

        <template v-else>
          <el-button text class="desktop-only" @click="goLogin">登录</el-button>
          <el-button type="primary" class="desktop-only" @click="goRegister">
            注册
          </el-button>
        </template>

        <el-button
          class="mobile-only"
          text
          circle
          aria-label="打开菜单"
          @click="drawerOpen = true"
        >
          <el-icon :size="20"><Menu /></el-icon>
        </el-button>
      </div>
    </div>

    <el-drawer v-model="drawerOpen" direction="rtl" size="72%" title="菜单">
      <div class="drawer-nav">
        <button class="drawer-link" type="button" @click="navigate('/')">正在热映</button>
        <button
          v-if="auth.isLoggedIn"
          class="drawer-link"
          type="button"
          @click="navigate('/orders')"
        >
          我的订单
        </button>
        <button
          v-if="auth.isLoggedIn"
          class="drawer-link"
          type="button"
          @click="navigate('/tickets')"
        >
          我的票夹
        </button>
        <button
          v-if="auth.hasAdminAccess"
          class="drawer-link"
          type="button"
          @click="navigate('/admin')"
        >
          后台管理
        </button>
        <button
          v-if="auth.isLoggedIn"
          class="drawer-link"
          type="button"
          @click="navigate('/profile')"
        >
          个人中心
        </button>
      </div>

      <template #footer>
        <div class="drawer-footer">
          <template v-if="auth.isLoggedIn">
            <el-button block @click="handleCommand('logout')">退出登录</el-button>
          </template>
          <template v-else>
            <el-button block @click="goLogin">登录</el-button>
            <el-button block type="primary" @click="goRegister">注册</el-button>
          </template>
        </div>
      </template>
    </el-drawer>
  </header>
</template>

<style scoped>
.app-header {
  position: sticky;
  top: 0;
  z-index: 50;
  background: rgba(20, 22, 26, 0.96);
  backdrop-filter: blur(12px);
  border-bottom: 1px solid rgba(255, 255, 255, 0.06);
}

.header-inner {
  height: var(--tc-header-height);
  display: flex;
  align-items: center;
  gap: 32px;
}

.brand {
  display: flex;
  align-items: center;
  gap: 10px;
  color: #fff;
  font-weight: 700;
  letter-spacing: -0.01em;
}

.brand-mark {
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  border-radius: 9px;
  background: var(--tc-brand);
  color: #14161a;
  font-weight: 800;
}

.desktop-nav {
  display: flex;
  gap: 24px;
  flex: 1;
}

.nav-link {
  color: rgba(255, 255, 255, 0.68);
  font-size: 14px;
  transition: color 0.2s;
}

.nav-link:hover,
.nav-link.router-link-exact-active {
  color: #fff;
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

.user-chip {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px 6px 6px;
  border: 1px solid rgba(255, 255, 255, 0.12);
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.04);
  color: #fff;
  cursor: pointer;
}

.user-chip:hover {
  background: rgba(255, 255, 255, 0.1);
}

.avatar {
  width: 26px;
  height: 26px;
  display: grid;
  place-items: center;
  border-radius: 50%;
  background: var(--tc-brand);
  color: #14161a;
  font-size: 12px;
  font-weight: 800;
}

.user-name {
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 14px;
}

.chevron {
  color: rgba(255, 255, 255, 0.6);
}

.mobile-only {
  display: none;
}

.drawer-nav {
  display: flex;
  flex-direction: column;
}

.drawer-link {
  padding: 14px 4px;
  text-align: left;
  background: none;
  border: none;
  border-bottom: 1px solid var(--tc-line);
  font-size: 15px;
  color: var(--tc-ink);
  cursor: pointer;
}

.drawer-footer {
  display: grid;
  gap: 10px;
}

@media (max-width: 768px) {
  .desktop-nav,
  .desktop-only {
    display: none;
  }

  .mobile-only {
    display: inline-flex;
  }

  .user-name {
    display: none;
  }
}
</style>
