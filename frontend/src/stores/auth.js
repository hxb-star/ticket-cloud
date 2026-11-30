import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import * as authApi from '@/api/auth'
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
  const token = ref(readString(STORAGE_KEYS.token))
  const user = ref(readJson(STORAGE_KEYS.user))
  const profile = ref(null)

  // 并发调用 fetchProfile 时复用同一个请求
  let profilePromise = null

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

  const roles = computed(() => user.value?.roles ?? [])
  const permissions = computed(() => user.value?.permissions ?? [])
  const hasAdminAccess = computed(() => permissions.value.length > 0)

  function can(permission) {
    return permissions.value.includes(permission)
  }

  function persist() {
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

  async function login(payload) {
    const data = await authApi.login(payload)
    token.value = data.token
    user.value = {
      userId: data.userId,
      username: data.username,
      nickname: data.nickname,
      roles: data.roles ?? [],
      permissions: data.permissions ?? [],
    }
    profile.value = null
    persist()
    return data
  }

  async function registerAndLogin(payload) {
    await authApi.register(payload)
    return login({ username: payload.username, password: payload.password })
  }

  async function fetchProfile(force = false) {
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
  function clearSession() {
    token.value = null
    user.value = null
    profile.value = null
    removeKey(STORAGE_KEYS.token)
    removeKey(STORAGE_KEYS.user)
  }

  function logout() {
    clearSession()
  }

  return {
    token,
    user,
    profile,
    isLoggedIn,
    displayName,
    roles,
    permissions,
    hasAdminAccess,
    can,
    login,
    registerAndLogin,
    fetchProfile,
    clearSession,
    logout,
  }
})
