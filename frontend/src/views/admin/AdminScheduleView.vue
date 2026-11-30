<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import dayjs from 'dayjs'
import {
  createSchedule,
  listAdminSchedules,
  listAllMovies,
  listCinemas,
  updateSchedule,
  updateScheduleStatus,
} from '@/api/admin'
import { useAuthStore } from '@/stores/auth'
import { formatDateTime, formatMoney } from '@/utils/format'

const auth = useAuthStore()
const canWrite = computed(() => auth.can('schedule:write'))

const loading = ref(false)
const schedules = ref([])
const movies = ref([])
const cinemas = ref([])

const filters = reactive({
  movieId: null,
  date: '',
  status: '',
})

const dialogVisible = ref(false)
const editingId = ref(null)
const submitting = ref(false)
const formRef = ref()

const form = reactive({
  movieId: null,
  cinemaId: null,
  hallName: '',
  startTime: '',
  endTime: '',
  price: 45,
  status: 1,
})

const rules = {
  movieId: [{ required: true, message: '请选择影片', trigger: 'change' }],
  cinemaId: [{ required: true, message: '请选择影院', trigger: 'change' }],
  hallName: [{ required: true, message: '请输入影厅', trigger: 'blur' }],
  startTime: [{ required: true, message: '请选择开始时间', trigger: 'change' }],
  endTime: [{ required: true, message: '请选择结束时间', trigger: 'change' }],
  price: [{ required: true, message: '请输入票价', trigger: 'blur' }],
}

const selectedMovie = computed(() =>
  movies.value.find((movie) => movie.id === form.movieId),
)

function autoFillEndTime() {
  // 编辑已有场次时不自动改结束时间，避免覆盖管理员原本设置的值
  if (editingId.value) return
  if (!form.startTime || !selectedMovie.value?.durationMin) return
  form.endTime = dayjs(form.startTime)
    .add(selectedMovie.value.durationMin, 'minute')
    .format('YYYY-MM-DDTHH:mm:ss')
}

watch(() => form.startTime, autoFillEndTime)
watch(() => form.movieId, autoFillEndTime)

async function loadOptions() {
  const [movieList, cinemaList] = await Promise.all([
    listAllMovies(),
    listCinemas(),
  ])
  movies.value = movieList
  cinemas.value = cinemaList
}

async function loadSchedules() {
  loading.value = true
  try {
    schedules.value = await listAdminSchedules({
      movieId: filters.movieId || undefined,
      date: filters.date || undefined,
      status:
        filters.status === '' || filters.status == null
          ? undefined
          : Number(filters.status),
    })
  } finally {
    loading.value = false
  }
}

watch(
  () => [filters.movieId, filters.date, filters.status],
  loadSchedules,
)

function resetForm() {
  form.movieId = null
  form.cinemaId = null
  form.hallName = ''
  form.startTime = ''
  form.endTime = ''
  form.price = 45
  form.status = 1
}

function openCreate() {
  editingId.value = null
  resetForm()
  dialogVisible.value = true
}

function openEdit(row) {
  editingId.value = row.id
  form.movieId = row.movieId
  form.cinemaId = row.cinemaId
  form.hallName = row.hallName ?? ''
  form.startTime = row.startTime ?? ''
  form.endTime = row.endTime ?? ''
  form.price = Number(row.price ?? 0)
  form.status = row.status ?? 1
  dialogVisible.value = true
}

async function submit() {
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  submitting.value = true
  try {
    const payload = { ...form }
    if (editingId.value) {
      await updateSchedule(editingId.value, payload)
      ElMessage.success('场次已更新')
    } else {
      await createSchedule(payload)
      ElMessage.success('场次已创建，座位已生成')
    }
    dialogVisible.value = false
    await loadSchedules()
  } finally {
    submitting.value = false
  }
}

async function toggleStatus(row) {
  const next = row.status === 1 ? 0 : 1
  const action = next === 1 ? '恢复' : '停售'
  try {
    await ElMessageBox.confirm(`确定${action}该场次吗？`, '提示', {
      confirmButtonText: action,
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  await updateScheduleStatus(row.id, next)
  ElMessage.success(`已${action}`)
  await loadSchedules()
}

onMounted(async () => {
  await loadOptions()
  await loadSchedules()
})
</script>

<template>
  <section class="admin-page">
    <div class="page-head">
      <h1>排片管理</h1>
      <div class="page-actions">
        <el-select v-model="filters.movieId" placeholder="全部影片" clearable class="filter-select">
          <el-option
            v-for="movie in movies"
            :key="movie.id"
            :label="movie.title"
            :value="movie.id"
          />
        </el-select>
        <el-date-picker
          v-model="filters.date"
          type="date"
          value-format="YYYY-MM-DD"
          placeholder="选择日期"
          class="filter-date"
        />
        <el-select v-model="filters.status" placeholder="全部状态" clearable class="status-select">
          <el-option label="可售" value="1" />
          <el-option label="停售" value="0" />
        </el-select>
        <el-button v-if="canWrite" type="primary" @click="openCreate">新增场次</el-button>
      </div>
    </div>

    <el-table v-loading="loading" :data="schedules" stripe>
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column prop="movieTitle" label="影片" min-width="140" />
      <el-table-column prop="cinemaName" label="影院" min-width="160" />
      <el-table-column prop="hallName" label="影厅" width="110" />
      <el-table-column label="开始时间" width="160">
        <template #default="{ row }">{{ formatDateTime(row.startTime) }}</template>
      </el-table-column>
      <el-table-column label="结束时间" width="160">
        <template #default="{ row }">{{ formatDateTime(row.endTime) }}</template>
      </el-table-column>
      <el-table-column label="票价" width="100">
        <template #default="{ row }">{{ formatMoney(row.price) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.status === 1 ? 'success' : 'info'">
            {{ row.status === 1 ? '可售' : '停售' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="canWrite" label="操作" width="160" fixed="right">
        <template #default="{ row }">
          <el-button link type="primary" @click="openEdit(row)">编辑</el-button>
          <el-button link type="warning" @click="toggleStatus(row)">
            {{ row.status === 1 ? '停售' : '恢复' }}
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '编辑场次' : '新增场次'"
      width="560px"
      destroy-on-close
    >
      <el-form ref="formRef" :model="form" :rules="rules" label-width="90px">
        <el-form-item label="影片" prop="movieId">
          <el-select v-model="form.movieId" placeholder="选择影片" filterable>
            <el-option
              v-for="movie in movies"
              :key="movie.id"
              :label="`${movie.title}（${movie.durationMin} 分钟）`"
              :value="movie.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="影院" prop="cinemaId">
          <el-select v-model="form.cinemaId" placeholder="选择影院" filterable>
            <el-option
              v-for="cinema in cinemas"
              :key="cinema.id"
              :label="`${cinema.name}（${cinema.city}）`"
              :value="cinema.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="影厅" prop="hallName">
          <el-input v-model="form.hallName" maxlength="64" placeholder="例如 1 号厅" />
        </el-form-item>
        <el-form-item label="开始时间" prop="startTime">
          <el-date-picker
            v-model="form.startTime"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="选择开始时间"
          />
        </el-form-item>
        <el-form-item label="结束时间" prop="endTime">
          <el-date-picker
            v-model="form.endTime"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm:ss"
            placeholder="选择结束时间"
          />
        </el-form-item>
        <el-form-item label="票价" prop="price">
          <el-input-number v-model="form.price" :min="0" :precision="2" :step="5" />
          <span class="unit">元</span>
        </el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="form.status">
            <el-radio :value="1">可售</el-radio>
            <el-radio :value="0">停售</el-radio>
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

.filter-select {
  width: 200px;
}

.filter-date {
  width: 160px;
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
