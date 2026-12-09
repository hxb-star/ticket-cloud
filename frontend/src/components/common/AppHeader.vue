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

// String 值的 slice() 方法会提取该字符串的一部分，并将其作为新字符串返回，而不会修改原始字符串。
const initial = computed(() => (auth.displayName || 'U').slice(0, 1).toUpperCase())

function goLogin() {
  drawerOpen.value = false
  // void 在这里纯粹是修饰性的，不加完全可以，运行时行为一模一样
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
  /* position: sticky  它让顶部导航栏 随页面正常滚动，直到碰到视口顶部就“粘”住不动 。
  必须搭配`top` /`bottom` /`left` /`right` 中的至少一个 （这里用`top: 0`） */
  position: sticky;
  top: 0;
  /* 控制 header 在 Z 轴（图层堆叠）上的层级 ——它决定了当元素互相重叠时，谁盖在谁上面
  数值越大越靠上	50 会盖住 10，10 盖住 auto（即 0）;
  只对“定位元素”生效	元素的 position 必须是 relative / absolute / fixed / sticky 之一；普通 static 元素写了也无效 */
  z-index: 50;
  /* alpha = 0.96，接近不透明 */
  background: rgba(20, 22, 26, 0.96);
  /* 
  backdrop-filter: blur(12px): 是给 header 做**「毛玻璃 / 磨砂玻璃」效果 的关键，它负责「模糊元素 背后**透过来的内容」，
  常用在吸顶导航、弹窗遮罩、Apple 风格的半透明面板上, 它是 依赖背景透明 才能看见的
  `blur()` 括号里的值 = 高斯模糊半径 ，单位是像素。
  值越大越糊：`4px` 轻微磨砂，`12px` 明显毛玻璃，`30px+` 几乎糊成色块 
  */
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
  /* 
  `grid` （网格布局）
  二维布局（行 + 列同时控制）
  小技巧： 居中一个元素 可以用`display: grid; place-items: center;` ，比 flex 更短,但多个子元素会重叠
  等价于flex写法:
    .center {
      display: flex;
      align-items: center;      交叉轴：垂直居中 
      justify-content: center;  主轴：水平居中 
    }
  */
  display: grid;
  /* 水平垂直同时居中 */
  place-items: center;
  border-radius: 9px;
  /* 
    background 会重置`background-color / image / position` 等一整套；
    如果只想改底色，更精确的写法是`background-color: var(--tc-brand)` 。
    你这里用简写没问题（因为没有其他背景属性冲突）
    `var(--tc-brand)` 的意思是： “把名为`--tc-brand` 的变量值取出来，填到这里” 。
    它本身不是颜色，只是一个「引用」。真正的颜色值在 tokens.css 中定义
  */
  background: var(--tc-brand);
  color: #14161a;
  font-weight: 800;
}

.desktop-nav {
  display: flex;
  gap: 24px;
  /* 
  占满剩余空间, 所以`flex: 1` 在这里的实际作用是： 
  让导航区"撑开"剩余宽度，把右侧的登录/头像区域挤到最右边 ，中间不留空档。
  不过右侧`.header-actions` 里已经有`margin-left: auto` ，本身也能把元素推到右边
  两者叠加后效果相同（右对齐），属于"双保险"写法
  */
  flex: 1;
}

.nav-link {
  color: rgba(255, 255, 255, 0.68);
  font-size: 14px;
  /* 
    `transition` 是「过渡动画」的简写属性，完整语法是：
    transition: <属性名> <持续时间> <缓动函数> <延迟>;
    transition: color 0.2s
    等价于 
      transition-property: color;         只对 color 做过渡 
      transition-duration: 0.2s;          时长 200ms 
      transition-timing-function: ease;   默认：快起慢停 
      transition-delay: 0s;               延迟 0s 
   */
  transition: color 0.2s;
}

/* 
  这是一个 选择器列表 ，逗号`,` 表示" 或 "：只要元素匹配其中任意一个条件，就用这套样式。
  相当于两条独立规则合并写：
  .nav-link:hover { color: #fff; }  鼠标悬停在该链接上	
  .nav-link.router-link-exact-active { color: #fff; }  当前路由精确等于该链接的 to,「我正停在这个页面」的持续标识

  `.router-link-exact-active` 从哪来?
    它 不是手写的 class ，是 Vue Router 自动加的
    <router-link to="/orders" class="nav-link">我的订单</router-link>
    `<router-link>` 最终渲染成`<a class="nav-link router-link-exact-active">`
*/
.nav-link:hover,
.nav-link.router-link-exact-active {
  color: #fff;
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  /* 推到最右侧 */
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

/* 这是一条标准 CSS 媒体查询 ，含义是： 只有当浏览器视口宽度小于或等于 768 像素时，里面的大括号内容才生效 。 */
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
