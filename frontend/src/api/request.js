import axios from 'axios'
import { ElMessage } from 'element-plus'
import { readString, removeKey, STORAGE_KEYS } from '@/utils/storage'
import { redirectToLogin } from '@/utils/navigation'

export class ApiError extends Error {
  constructor(code, message, httpStatus) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.httpStatus = httpStatus
  }
}

const DEFAULT_MESSAGES = {
  400: '请求参数有误',
  401: '登录已过期，请重新登录',
  403: '无权访问',
  404: '资源不存在',
  409: '数据冲突，请重试',
  429: '请求过于频繁，请稍后再试',
  500: '系统繁忙，请稍后重试',
}

const instance = axios.create({
  baseURL: import.meta.env.VITE_API_BASE || '/api',
  timeout: 10_000,
})

instance.interceptors.request.use((config) => {
  const token = readString(STORAGE_KEYS.token)
  if (token) {
    config.headers.set('Authorization', `Bearer ${token}`)
  }
  return config
})

let redirecting = false

function onUnauthorized(message, config, httpStatus) {
  removeKey(STORAGE_KEYS.token)
  removeKey(STORAGE_KEYS.user)
  // 通知 Pinia 清空内存状态（App.vue 监听）
  window.dispatchEvent(new Event('tc:unauthorized'))

  const path = window.location.pathname
  const alreadyOnAuthPage = path.startsWith('/login') || path.startsWith('/register')

  if (!config.skipAuthRedirect && !alreadyOnAuthPage && !redirecting) {
    redirecting = true
    ElMessage.warning('登录已过期，请重新登录')
    redirectToLogin(path + window.location.search)
    // 防止并发 401 重复跳转
    window.setTimeout(() => {
      redirecting = false
    }, 1000)
  }

  return Promise.reject(new ApiError(401, message || '登录已过期', httpStatus))
}

function handleFailure(code, message, config, httpStatus) {
  // 登录接口的 401 是「用户名或密码错误」，不是会话过期
  if (code === 401 && !config.skipAuthRedirect) {
    return onUnauthorized(message, config, httpStatus)
  }

  const err = new ApiError(code, message || DEFAULT_MESSAGES[code] || '操作失败', httpStatus)

  // 409 由选座页专门处理，不弹全局提示
  if (!config.silent && code !== 409) {
    ElMessage.error(err.message)
  }

  return Promise.reject(err)
}

instance.interceptors.response.use(
  (response) => {
    const config = response.config
    const body = response.data

    // 代理返回 HTML 错误页、或后端返回了非约定格式
    if (!body || typeof body !== 'object' || typeof body.code !== 'number') {
      return handleFailure(500, '服务返回了无法识别的数据', config)
    }

    if (body.code === 200) {
      // 拦截器直接解包，调用方拿到的是 data
      return body.data
    }

    return handleFailure(body.code, body.message, config)
  },
  (error) => {
    const config = error.config ?? {}

    if (!error.response) {
      const message =
        error.code === 'ECONNABORTED'
          ? '请求超时，请稍后重试'
          : '无法连接服务器，请确认后端服务已启动'
      const err = new ApiError(0, message)
      if (!config.silent) ElMessage.error(message)
      return Promise.reject(err)
    }

    const status = error.response.status
    const body = error.response.data
    const code = typeof body?.code === 'number' ? body.code : status
    const message = body?.message || `请求失败（HTTP ${status}）`

    return handleFailure(code, message, config, status)
  },
)

/** 返回值已被响应拦截器解包为 data */
export function request(config) {
  return instance.request(config)
}

export const http = {
  get(url, config) {
    return request({ ...config, method: 'GET', url })
  },
  post(url, data, config) {
    return request({ ...config, method: 'POST', url, data })
  },
  put(url, data, config) {
    return request({ ...config, method: 'PUT', url, data })
  },
  patch(url, data, config) {
    return request({ ...config, method: 'PATCH', url, data })
  },
}
