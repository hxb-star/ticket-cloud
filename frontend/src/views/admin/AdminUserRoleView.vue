<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { assignUserRoles, listAdminUsers, listRoles } from '@/api/admin'
import { useAuthStore } from '@/stores/auth'

const auth = useAuthStore()
const canWrite = computed(() => auth.can('rbac:write'))

const loading = ref(false)
const saving = ref(false)
const users = ref([])
const roles = ref([])
const keyword = ref('')

const dialogVisible = ref(false)
const currentUser = ref(null)
const selectedRoleCodes = ref([])

async function loadRoles() {
  roles.value = await listRoles()
}

async function loadUsers() {
  loading.value = true
  try {
    users.value = await listAdminUsers(keyword.value.trim())
  } finally {
    loading.value = false
  }
}

function openAssign(user) {
  currentUser.value = user
  selectedRoleCodes.value = user.roles.map((role) => role.code)
  dialogVisible.value = true
}

async function save() {
  if (!currentUser.value) return
  saving.value = true
  try {
    await assignUserRoles(currentUser.value.userId, selectedRoleCodes.value)
    ElMessage.success('角色已更新，该用户需要重新登录后生效')
    dialogVisible.value = false
    await loadUsers()
  } finally {
    saving.value = false
  }
}

onMounted(async () => {
  await Promise.all([loadRoles(), loadUsers()])
})
</script>

<template>
  <section class="admin-page">
    <div class="page-head">
      <h1>用户角色</h1>
      <div class="page-actions">
        <el-input
          v-model="keyword"
          placeholder="搜索用户名 / 昵称"
          clearable
          class="search"
          @keyup.enter="loadUsers"
          @clear="loadUsers"
        />
        <el-button @click="loadUsers">查询</el-button>
      </div>
    </div>

    <el-table v-loading="loading" :data="users" stripe>
      <el-table-column prop="userId" label="ID" width="80" />
      <el-table-column prop="username" label="用户名" min-width="140" />
      <el-table-column prop="nickname" label="昵称" min-width="120" />
      <el-table-column prop="phone" label="手机号" min-width="140" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.status === 1 ? 'success' : 'danger'">
            {{ row.status === 1 ? '正常' : '禁用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="角色" min-width="220">
        <template #default="{ row }">
          <el-tag
            v-for="role in row.roles"
            :key="role.code"
            class="role-tag"
            type="info"
          >
            {{ role.name }}
          </el-tag>
          <span v-if="!row.roles.length" class="muted">未分配</span>
        </template>
      </el-table-column>
      <el-table-column v-if="canWrite" label="操作" width="120" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openAssign(row)">分配角色</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog v-model="dialogVisible" title="分配角色" width="520px">
      <div v-if="currentUser" class="assign-user">
        用户：{{ currentUser.username }}（{{ currentUser.nickname || '未设置昵称' }}）
      </div>
      <el-checkbox-group v-model="selectedRoleCodes" class="role-list">
        <el-checkbox
          v-for="role in roles"
          :key="role.code"
          :value="role.code"
          class="role-item"
        >
          <div class="role-name">{{ role.name }}（{{ role.code }}）</div>
          <div class="role-desc">{{ role.description }}</div>
          <div class="role-perms">
            权限：{{ role.permissions.length ? role.permissions.join('、') : '无' }}
          </div>
        </el-checkbox>
      </el-checkbox-group>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.admin-page {
  background: #fff;
  border-radius: 12px;
  padding: 20px;
}

.page-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
  flex-wrap: wrap;
}

.page-head h1 {
  font-size: 20px;
  margin: 0;
}

.page-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.search {
  width: 220px;
}

.role-tag {
  margin-right: 6px;
  margin-bottom: 4px;
}

.muted {
  color: var(--tc-ink-3, #6b7280);
  font-size: 13px;
}

.assign-user {
  margin-bottom: 16px;
  color: var(--tc-ink-2, #4b5563);
}

.role-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.role-item {
  height: auto;
  align-items: flex-start;
  padding: 10px;
  border: 1px solid var(--tc-line, #e5e7eb);
  border-radius: 8px;
}

.role-name {
  font-weight: 600;
  color: var(--tc-ink, #111827);
}

.role-desc,
.role-perms {
  font-size: 12px;
  color: var(--tc-ink-3, #6b7280);
  line-height: 1.6;
}
</style>
