<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { ApiError } from '@/api/request'
import { isSafeRedirect } from '@/utils/navigation'
import {
  readString,
  removeKey,
  STORAGE_KEYS,
  writeString,
} from '@/utils/storage'

const auth = useAuthStore()
const router = useRouter()
const route = useRoute()

const formRef = ref<FormInstance>()
const loading = ref(false)
const errorMessage = ref('')

const remembered = readString(STORAGE_KEYS.rememberUsername) ?? ''
const form = reactive({
  username: remembered,
  password: '',
  remember: !!remembered,
})

const rules: FormRules = {
  username: [
    { required: true, message: '请输入用户名', trigger: 'blur' },
    { min: 3, max: 32, message: '用户名长度需在 3-32 之间', trigger: 'blur' },
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 6, max: 64, message: '密码长度需在 6-64 之间', trigger: 'blur' },
  ],
}

async function submit(): Promise<void> {
  if (loading.value) return

  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  loading.value = true
  errorMessage.value = ''

  try {
    await auth.login({
      username: form.username.trim(),
      password: form.password,
    })

    if (form.remember) {
      writeString(STORAGE_KEYS.rememberUsername, form.username.trim())
    } else {
      removeKey(STORAGE_KEYS.rememberUsername)
    }

    ElMessage.success('登录成功')
    const redirect = route.query.redirect as string | undefined
    await router.replace(isSafeRedirect(redirect) ? redirect : '/')
  } catch (e) {
    errorMessage.value =
      e instanceof ApiError ? e.message : '登录失败，请稍后重试'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="auth-form">
    <h2>欢迎回来</h2>
    <p class="subtitle">登录后即可选座购票</p>

    <el-alert
      v-if="errorMessage"
      :title="errorMessage"
      type="error"
      :closable="false"
      show-icon
      class="form-alert"
    />

    <el-form
      ref="formRef"
      :model="form"
      :rules="rules"
      label-position="top"
      size="large"
      @submit.prevent="submit"
    >
      <el-form-item label="用户名" prop="username">
        <el-input
          v-model="form.username"
          placeholder="请输入用户名"
          autocomplete="username"
          clearable
        />
      </el-form-item>

      <el-form-item label="密码" prop="password">
        <el-input
          v-model="form.password"
          type="password"
          placeholder="请输入密码"
          autocomplete="current-password"
          show-password
          @keyup.enter="submit"
        />
      </el-form-item>

      <div class="form-row">
        <el-checkbox v-model="form.remember">记住用户名</el-checkbox>
        <router-link to="/register" class="link">还没有账号？去注册</router-link>
      </div>

      <el-button
        type="primary"
        size="large"
        class="submit"
        :loading="loading"
        native-type="submit"
      >
        登录
      </el-button>
    </el-form>

    <p class="hint">演示账号：alice / 123456，bob / 123456</p>
  </div>
</template>

<style scoped>
.auth-form h2 {
  font-size: 28px;
  letter-spacing: -0.02em;
}

.subtitle {
  color: var(--tc-ink-3);
  margin: 6px 0 24px;
}

.form-alert {
  margin-bottom: 16px;
}

.form-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 20px;
  font-size: 13px;
}

.link {
  color: var(--tc-brand-dark);
}

.submit {
  width: 100%;
}

.hint {
  margin-top: 20px;
  color: var(--tc-ink-3);
  font-size: 12px;
  text-align: center;
}
</style>
