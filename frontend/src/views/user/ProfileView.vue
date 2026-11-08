<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { useAsync } from '@/composables/useAsync'
import PageError from '@/components/common/PageError.vue'
import PageLoading from '@/components/common/PageLoading.vue'

const auth = useAuthStore()
const router = useRouter()

const { data: profile, loading, error, refresh } = useAsync(() =>
  auth.fetchProfile(true),
)

const initial = computed(() =>
  (profile.value?.nickname || profile.value?.username || 'U')
    .slice(0, 1)
    .toUpperCase(),
)

async function logout(): Promise<void> {
  try {
    await ElMessageBox.confirm('确认退出登录？', '提示', {
      confirmButtonText: '退出',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }

  auth.logout()
  ElMessage.success('已退出登录')
  await router.push('/')
}
</script>

<template>
  <div class="tc-container profile-page">
    <PageLoading v-if="loading" variant="detail" :rows="5" />
    <PageError v-else-if="error" :message="error.message" @retry="refresh" />

    <template v-else-if="profile">
      <section class="profile-card tc-card">
        <div class="avatar" aria-hidden="true">{{ initial }}</div>

        <div class="identity">
          <h1>{{ profile.nickname || profile.username }}</h1>
          <p class="username">@{{ profile.username }}</p>
        </div>

        <dl class="info-list">
          <div>
            <dt>用户 ID</dt>
            <dd>{{ profile.userId }}</dd>
          </div>
          <div>
            <dt>昵称</dt>
            <dd>{{ profile.nickname || '未设置' }}</dd>
          </div>
          <div>
            <dt>手机号</dt>
            <dd>{{ profile.phone || '未绑定' }}</dd>
          </div>
        </dl>
      </section>

      <section class="actions-card tc-card">
        <router-link to="/orders" class="action-item">
          <span class="action-title">我的订单</span>
          <span class="action-desc">查看订单状态与观影记录</span>
          <span class="action-arrow" aria-hidden="true">→</span>
        </router-link>

        <button type="button" class="action-item" @click="router.push('/')">
          <span class="action-title">继续选片</span>
          <span class="action-desc">浏览正在热映的影片</span>
          <span class="action-arrow" aria-hidden="true">→</span>
        </button>

        <button type="button" class="action-item is-danger" @click="logout">
          <span class="action-title">退出登录</span>
          <span class="action-desc">清除本机的登录状态</span>
          <span class="action-arrow" aria-hidden="true">→</span>
        </button>
      </section>
    </template>
  </div>
</template>

<style scoped>
.profile-page {
  max-width: 720px;
}

.profile-card {
  display: grid;
  grid-template-columns: auto 1fr;
  gap: 20px 24px;
  padding: 28px;
  align-items: center;
}

.avatar {
  width: 72px;
  height: 72px;
  display: grid;
  place-items: center;
  border-radius: 50%;
  background: linear-gradient(135deg, var(--tc-brand), #d08a28);
  color: #14161a;
  font-size: 30px;
  font-weight: 800;
}

.identity h1 {
  font-size: 26px;
  letter-spacing: -0.02em;
}

.username {
  color: var(--tc-ink-3);
  font-size: 14px;
}

.info-list {
  grid-column: 1 / -1;
  display: grid;
  gap: 12px;
  margin: 8px 0 0;
  padding-top: 20px;
  border-top: 1px dashed var(--tc-line);
}

.info-list > div {
  display: flex;
  gap: 16px;
}

.info-list dt {
  flex: 0 0 84px;
  color: var(--tc-ink-3);
  font-size: 13px;
}

.info-list dd {
  margin: 0;
  color: var(--tc-ink-2);
}

.actions-card {
  margin-top: 16px;
  padding: 8px 20px;
}

.action-item {
  width: 100%;
  display: grid;
  grid-template-columns: 1fr auto;
  grid-template-rows: auto auto;
  gap: 2px 16px;
  padding: 16px 4px;
  border: none;
  border-bottom: 1px solid var(--tc-line);
  background: none;
  text-align: left;
  cursor: pointer;
  color: var(--tc-ink);
}

.action-item:last-child {
  border-bottom: none;
}

.action-title {
  font-weight: 600;
}

.action-desc {
  grid-column: 1 / 2;
  color: var(--tc-ink-3);
  font-size: 13px;
}

.action-arrow {
  grid-column: 2 / 3;
  grid-row: 1 / 3;
  align-self: center;
  color: var(--tc-ink-3);
  font-size: 18px;
}

.action-item:hover .action-arrow {
  color: var(--tc-brand-dark);
}

.action-item.is-danger .action-title {
  color: var(--tc-danger);
}

@media (max-width: 640px) {
  .profile-card {
    grid-template-columns: 1fr;
    justify-items: start;
    padding: 20px;
  }
}
</style>
