export const STORAGE_KEYS = {
  token: 'tc_token',
  user: 'tc_user',
  rememberUsername: 'tc_remember_username',
}

export function readString(key) {
  try {
    return window.localStorage.getItem(key)
  } catch {
    return null
  }
}

export function writeString(key, value) {
  try {
    window.localStorage.setItem(key, value)
  } catch {
    // 隐私模式或存储已满时忽略，内存状态仍然可用
  }
}

export function readJson(key) {
  const raw = readString(key)
  if (!raw) return null
  try {
    return JSON.parse(raw)
  } catch {
    return null
  }
}

export function writeJson(key, value) {
  try {
    window.localStorage.setItem(key, JSON.stringify(value))
  } catch {
    // ignore
  }
}

export function removeKey(key) {
  try {
    window.localStorage.removeItem(key)
  } catch {
    // ignore
  }
}
