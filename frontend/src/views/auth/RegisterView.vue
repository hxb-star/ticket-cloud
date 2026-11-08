<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, type FormInstance, type FormRules } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { ApiError } from '@/api/request'

const auth = useAuthStore()
const router = useRouter()

const formRef = ref<FormInstance>()
const loading = ref(false)
const errorMessage = ref('')

const form = reactive({
  username: '',
  password: '',
  confirmPassword: '',
  nickname: '',
  phone: '',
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
  confirmPassword: [
    { required: true, message: '请再次输入密码', trigger: 'blur' },
    {
      validator: (
        _rule: unknown,
        value: string,
        callback: (error?: string | Error) => void,
      ) => {
        if (value !== form.password) {
          callback(new Error('两次输入的密码不一致'))
          return
        }
        callback()
      },
      trigger: 'blur',
    },
  ],
  phone: [
    {
      validator: (
        _rule: unknown,
        value: string,
        callback: (error?: string | Error) => void,
      ) => {
        if (!value || /^1[3-9]\d{9}$/.test(value)) {
          callback()
          return
        }
        callback(new Error('手机号格式不正确'))
      },
      trigger: 'blur',
    },
  ],
}

async function submit(): Promise<void> {
  if (loading.value) return

  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  loading.value = true
  errorMessage.value = ''

  try {
    await auth.registerAndLogin({
      username: form.username.trim(),
      password: form.password,
      nickname: form.nickname.trim() || undefined,
      phone: form.phone.trim() || undefined,
    })

    ElMessage.success('注册成功，已自动登录')
    await router.replace('/')
  } catch (e) {
    errorMessage.value =
      e instanceof ApiError ? e.message : '注册失败，请稍后重试'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="auth-form">
    <h2>创建账号</h2>
    <p class="subtitle">注册后即可在线选座购票</p>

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
          placeholder="3-32 个字符"
          autocomplete="username"
          clearable
        />
      </el-form-item>

      <el-form-item label="密码" prop="password">
        <el-input
          v-model="form.password"
          type="password"
          placeholder="6-64 个字符"
          autocomplete="new-password"
          show-password
        />
      </el-form-item>

      <el-form-item label="确认密码" prop="confirmPassword">
        <el-input
          v-model="form.confirmPassword"
          type="password"
          placeholder="再次输入密码"
          autocomplete="new-password"
          show-password
        />
      </el-form-item>

      <el-form-item label="昵称（可选）" prop="nickname">
        <el-input v-model="form.nickname" placeholder="展示在页面右上角" clearable />
      </el-form-item>

      <el-form-item label="手机号（可选）" prop="phone">
        <el-input v-model="form.phone" placeholder="11 位手机号" clearable />
      </el-form-item>

      <el-button
        type="primary"
        size="large"
        class="submit"
        :loading="loading"
        native-type="submit"
      >
        注册并登录
      </el-button>
    </el-form>

    <p class="footer-link">
      已有账号？<router-link to="/login">去登录</router-link>
    </p>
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

.submit {
  width: 100%;
  margin-top: 4px;
}

.footer-link {
  margin-top: 20px;
  text-align: center;
  color: var(--tc-ink-3);
  font-size: 13px;
}

.footer-link a {
  color: var(--tc-brand-dark);
}
</style>
