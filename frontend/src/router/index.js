import { createRouter, createWebHistory } from 'vue-router'
import { ElMessage } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { isSafeRedirect } from '@/utils/navigation'
import { isTokenExpired } from '@/utils/token'

const routes = [
  {
    path: '/',
    component: () => import('@/layouts/MainLayout.vue'),
    children: [
      {
        path: '',
        name: 'movie-list',
        component: () => import('@/views/movie/MovieListView.vue'),
        meta: { title: '正在热映' },
      },
      {
        path: 'movies/:id(\\d+)',
        name: 'movie-detail',
        component: () => import('@/views/movie/MovieDetailView.vue'),
        meta: { title: '影片详情' },
      },
      {
        path: 'schedules/:id(\\d+)/seats',
        name: 'seat-select',
        component: () => import('@/views/seat/SeatSelectView.vue'),
        meta: { requiresAuth: true, title: '选座' },
      },
      {
        path: 'orders',
        name: 'order-list',
        component: () => import('@/views/order/OrderListView.vue'),
        meta: { requiresAuth: true, title: '我的订单' },
      },
      {
        path: 'orders/:orderNo',
        name: 'order-detail',
        component: () => import('@/views/order/OrderDetailView.vue'),
        meta: { requiresAuth: true, title: '订单详情' },
      },
      {
        path: 'orders/:orderNo/pay',
        name: 'payment',
        component: () => import('@/views/order/PaymentView.vue'),
        meta: { requiresAuth: true, title: '支付' },
      },
      {
        path: 'tickets',
        name: 'ticket-list',
        component: () => import('@/views/ticket/TicketListView.vue'),
        meta: { requiresAuth: true, title: '我的票夹' },
      },
      {
        path: 'profile',
        name: 'profile',
        component: () => import('@/views/user/ProfileView.vue'),
        meta: { requiresAuth: true, title: '个人中心' },
      },
      {
        path: ':pathMatch(.*)*',
        name: 'not-found',
        component: () => import('@/views/NotFoundView.vue'),
        meta: { title: '页面不存在' },
      },
    ],
  },
  {
    path: '/',
    component: () => import('@/layouts/AuthLayout.vue'),
    children: [
      {
        path: 'login',
        name: 'login',
        component: () => import('@/views/auth/LoginView.vue'),
        meta: { guestOnly: true, title: '登录' },
      },
      {
        path: 'register',
        name: 'register',
        component: () => import('@/views/auth/RegisterView.vue'),
        meta: { guestOnly: true, title: '注册' },
      },
    ],
  },
  {
    path: '/admin',
    component: () => import('@/layouts/AdminLayout.vue'),
    meta: { requiresAuth: true, requiresAdmin: true },
    children: [
      {
        path: 'movies',
        name: 'admin-movies',
        component: () => import('@/views/admin/AdminMovieView.vue'),
        meta: {
          requiresAuth: true,
          requiresAdmin: true,
          perm: 'movie:read',
          title: '影片管理',
        },
      },
      {
        path: 'schedules',
        name: 'admin-schedules',
        component: () => import('@/views/admin/AdminScheduleView.vue'),
        meta: {
          requiresAuth: true,
          requiresAdmin: true,
          perm: 'schedule:read',
          title: '排片管理',
        },
      },
      {
        path: 'users',
        name: 'admin-users',
        component: () => import('@/views/admin/AdminUserRoleView.vue'),
        meta: {
          requiresAuth: true,
          requiresAdmin: true,
          perm: 'rbac:read',
          title: '用户角色',
        },
      },
    ],
  },
]

const ADMIN_HOME = [
  { path: '/admin/movies', perm: 'movie:read' },
  { path: '/admin/schedules', perm: 'schedule:read' },
  { path: '/admin/users', perm: 'rbac:read' },
]

function firstAdminPath(auth) {
  return ADMIN_HOME.find((item) => auth.can(item.perm))?.path ?? null
}

const router = createRouter({
  history: createWebHistory(import.meta.env.BASE_URL),
  routes,
  scrollBehavior(_to, _from, savedPosition) {
    return savedPosition ?? { top: 0 }
  },
})

router.beforeEach((to) => {
  const auth = useAuthStore()

  document.title = to.meta.title
    ? `${to.meta.title} - Ticket Cloud`
    : 'Ticket Cloud'

  if (to.meta.requiresAuth) {
    if (!auth.token) {
      // 不额外弹 toast：登录页本身就是明确的提示，
      // 叠在顶部还会挡住固定导航栏。
      // 导航守卫里返回重定向目标
      return {
        name: 'login',
        query: { redirect: to.fullPath },
      }
    }
    if (isTokenExpired(auth.token)) {
      auth.clearSession()
      ElMessage.warning('登录已过期，请重新登录')
      return {
        name: 'login',
        query: { redirect: to.fullPath },
      }
    }
  }

  if (to.meta.requiresAdmin) {
    if (!auth.hasAdminAccess) {
      ElMessage.error('没有管理员权限')
      return { name: 'movie-list' }
    }

    if (to.path === '/admin') {
      const path = firstAdminPath(auth)
      return path ? { path } : { name: 'movie-list' }
    }

    if (to.meta.perm && !auth.can(to.meta.perm)) {
      ElMessage.error('没有权限')
      return { name: 'movie-list' }
    }
  }

  if (to.meta.guestOnly && auth.isLoggedIn) {
    return isSafeRedirect(to.query.redirect)
      ? { path: to.query.redirect }
      : { name: 'movie-list' }
  }

  return true
})

export default router
