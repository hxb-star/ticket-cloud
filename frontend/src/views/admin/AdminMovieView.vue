<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  createMovie,
  listAllMovies,
  updateMovie,
  updateMovieStatus,
} from '@/api/admin'
import { useAuthStore } from '@/stores/auth'
import { formatDate } from '@/utils/format'

const auth = useAuthStore()
const canWrite = computed(() => auth.can('movie:write'))

const loading = ref(false)
const movies = ref([])
const keyword = ref('')
const statusFilter = ref('')
const dialogVisible = ref(false)
const editingId = ref(null)
const submitting = ref(false)
const formRef = ref()

const form = reactive({
  title: '',
  director: '',
  actors: '',
  durationMin: 120,
  rating: 8.0,
  releaseDate: '',
  status: 1,
})

const rules = {
  title: [{ required: true, message: '请输入片名', trigger: 'blur' }],
  durationMin: [{ required: true, message: '请输入片长', trigger: 'blur' }],
  releaseDate: [{ required: true, message: '请选择上映日期', trigger: 'change' }],
}

const filtered = computed(() => {
  const key = keyword.value.trim().toLowerCase()
  return movies.value.filter((movie) => {
    const hasStatusFilter =
      statusFilter.value !== '' && statusFilter.value != null
    if (hasStatusFilter && movie.status !== Number(statusFilter.value)) {
      return false
    }
    if (!key) return true
    return [movie.title, movie.director, movie.actors].some((field) =>
      String(field ?? '').toLowerCase().includes(key),
    )
  })
})

async function load() {
  loading.value = true
  try {
    movies.value = await listAllMovies()
  } finally {
    loading.value = false
  }
}

function resetForm() {
  form.title = ''
  form.director = ''
  form.actors = ''
  form.durationMin = 120
  form.rating = 8.0
  form.releaseDate = ''
  form.status = 1
}

function openCreate() {
  editingId.value = null
  resetForm()
  dialogVisible.value = true
}

function openEdit(movie) {
  editingId.value = movie.id
  form.title = movie.title ?? ''
  form.director = movie.director ?? ''
  form.actors = movie.actors ?? ''
  form.durationMin = movie.durationMin ?? 120
  form.rating = Number(movie.rating ?? 8.0)
  form.releaseDate = movie.releaseDate ?? ''
  form.status = movie.status ?? 1
  dialogVisible.value = true
}

async function submit() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    const payload = { ...form }
    if (editingId.value) {
      await updateMovie(editingId.value, payload)
      ElMessage.success('影片已更新')
    } else {
      await createMovie(payload)
      ElMessage.success('影片已创建')
    }
    dialogVisible.value = false
    await load()
  } finally {
    submitting.value = false
  }
}

async function toggleStatus(movie) {
  const next = movie.status === 1 ? 0 : 1
  const action = next === 1 ? '上架' : '下架'
  try {
    await ElMessageBox.confirm(`确定${action}《${movie.title}》吗？`, '提示', {
      confirmButtonText: action,
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  await updateMovieStatus(movie.id, next)
  ElMessage.success(`已${action}`)
  await load()
}

onMounted(load)
</script>

<template>
  <section class="admin-page">
    <div class="page-head">
      <h1>影片管理</h1>
      <div class="page-actions">
        <el-input
          v-model="keyword"
          placeholder="搜索片名 / 导演 / 主演"
          clearable
          class="search"
        />
        <el-select v-model="statusFilter" placeholder="全部状态" clearable class="status-select">
          <el-option label="上架" value="1" />
          <el-option label="下架" value="0" />
        </el-select>
        <el-button v-if="canWrite" type="primary" @click="openCreate">新增影片</el-button>
      </div>
    </div>

    <el-table v-loading="loading" :data="filtered" stripe>
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="title" label="片名" min-width="140" />
      <el-table-column prop="director" label="导演" min-width="120" />
      <el-table-column prop="actors" label="主演" min-width="180" />
      <el-table-column prop="durationMin" label="片长" width="80">
        <template #default="{ row }">{{ row.durationMin }} 分钟</template>
      </el-table-column>
      <el-table-column prop="rating" label="评分" width="80" />
      <el-table-column label="上映日期" width="120">
        <template #default="{ row }">{{ formatDate(row.releaseDate) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.status === 1 ? 'success' : 'info'">
            {{ row.status === 1 ? '上架' : '下架' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="canWrite" label="操作" width="160" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
          <el-button link type="warning" @click="toggleStatus(row)">
            {{ row.status === 1 ? '下架' : '上架' }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '编辑影片' : '新增影片'"
      width="520px"
      destroy-on-close
    >
      <el-form ref="formRef" :model="form" :rules="rules" label-width="80px">
        <el-form-item label="片名" prop="title">
          <el-input v-model="form.title" maxlength="128" />
        </el-form-item>
        <el-form-item label="导演">
          <el-input v-model="form.director" maxlength="64" />
        </el-form-item>
        <el-form-item label="主演">
          <el-input v-model="form.actors" maxlength="255" placeholder="多人用英文逗号分隔" />
        </el-form-item>
        <el-form-item label="片长" prop="durationMin">
          <el-input-number v-model="form.durationMin" :min="1" :max="600" />
          <span class="unit">分钟</span>
        </el-form-item>
        <el-form-item label="评分">
          <el-input-number v-model="form.rating" :min="0" :max="10" :step="0.1" :precision="1" />
        </el-form-item>
        <el-form-item label="上映日期" prop="releaseDate">
          <el-date-picker
            v-model="form.releaseDate"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="选择日期"
          />
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="form.status">
            <el-radio :value="1">上架</el-radio>
            <el-radio :value="0">下架</el-radio>
          </el-radio-group>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submit">保存</el-button>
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
  flex-wrap: wrap;
}

.search {
  width: 220px;
}

.status-select {
  width: 130px;
}

.unit {
  margin-left: 8px;
  color: var(--tc-ink-3, #6b7280);
  font-size: 13px;
}
</style>
