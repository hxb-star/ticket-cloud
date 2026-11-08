export const USERNAME_MIN = 3
export const USERNAME_MAX = 32
export const PASSWORD_MIN = 6
export const PASSWORD_MAX = 64

export function validateUsername(value: string): string | null {
  const v = value.trim()
  if (!v) return '请输入用户名'
  if (v.length < USERNAME_MIN || v.length > USERNAME_MAX) {
    return `用户名长度需在 ${USERNAME_MIN}-${USERNAME_MAX} 之间`
  }
  return null
}

export function validatePassword(value: string): string | null {
  if (!value) return '请输入密码'
  if (value.length < PASSWORD_MIN || value.length > PASSWORD_MAX) {
    return `密码长度需在 ${PASSWORD_MIN}-${PASSWORD_MAX} 之间`
  }
  return null
}

export function validateConfirmPassword(
  password: string,
  confirm: string,
): string | null {
  if (!confirm) return '请再次输入密码'
  if (password !== confirm) return '两次输入的密码不一致'
  return null
}

export function validatePhone(value: string): string | null {
  if (!value) return null
  return /^1[3-9]\d{9}$/.test(value) ? null : '手机号格式不正确'
}
