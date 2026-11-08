import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import * as authApi from '@/api/auth'
import type {
  LoginRequest,
  ProfileResponse,
  RegisterRequest,
  UserInfo,
} from '@/types/api'
import {
  readJson,
  readString,
  removeKey,
  STORAGE_KEYS,
  writeJson,
  writeString,
} from '@/utils/storage'
import { isTokenExpired } from '@/utils/token'

export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(readString(STORAGE_KEYS.token))
  const user = ref<UserInfo | null>(readJson<UserInfo>(STORAGE_KEYS.user))
  const profile = ref<ProfileResponse | null>(null)

  // 并发调用 fetchProfile 时复用同一个请求
  let profilePromise: Promise<ProfileResponse> | null = null

  const isLoggedIn = computed(
    () => !!token.value && !isTokenExpired(token.value),
  )

  const displayName = computed(
    () =>
      profile.value?.nickname ||
      user.value?.nickname ||
      user.value?.username ||
      '',
  )

  function persist(): void {
    if (token.value) {
      writeString(STORAGE_KEYS.token, token.value)
    } else {
      removeKey(STORAGE_KEYS.token)
    }

    if (user.value) {
      writeJson(STORAGE_KEYS.user, user.value)
    } else {
      removeKey(STORAGE_KEYS.user)
    }
  }

  async function login(payload: LoginRequest) {
    const data = await authApi.login(payload)
    token.value = data.token
    user.value = {
      userId: data.userId,
      username: data.username,
      nickname: data.nickname,
    }
    profile.value = null
    persist()
    return data
  }

  async function registerAndLogin(payload: RegisterRequest) {
    await authApi.register(payload)
    return login({ username: payload.username, password: payload.password })
  }

  async function fetchProfile(force = false): Promise<ProfileResponse> {
    if (!force && profile.value) return profile.value
    if (profilePromise) return profilePromise

    profilePromise = authApi
      .getProfile()
      .then((data) => {
        profile.value = data
        return data
      })
      .finally(() => {
        profilePromise = null
      })

    return profilePromise
  }

  /** 清空认证状态（401 或主动退出时调用） */
  function clearSession(): void {
    token.value = null
    user.value = null
    profile.value = null
    removeKey(STORAGE_KEYS.token)
    removeKey(STORAGE_KEYS.user)
  }

  function logout(): void {
    clearSession()
  }

  return {
    token,
    user,
    profile,
    isLoggedIn,
    displayName,
    login,
    registerAndLogin,
    fetchProfile,
    clearSession,
    logout,
  }
})
