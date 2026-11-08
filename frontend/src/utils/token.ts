export interface JwtPayload {
  sub?: string
  username?: string
  exp?: number
  iat?: number
  [key: string]: unknown
}

/**
 * 解析 JWT 的 payload。
 *
 * 只用于前端体验优化（提前判断过期、展示用户名），【不校验签名】——
 * 服务端仍然是唯一权威，token 被篡改后请求会被网关拒绝。
 */
export function parseJwt(token: string): JwtPayload | null {
  const parts = token.split('.')
  if (parts.length < 2) return null

  const base64 = parts[1].replace(/-/g, '+').replace(/_/g, '/')
  const padded = base64.padEnd(Math.ceil(base64.length / 4) * 4, '=')

  try {
    const binary = window.atob(padded)
    const escaped = Array.from(binary)
      .map((ch) => `%${ch.charCodeAt(0).toString(16).padStart(2, '0')}`)
      .join('')
    return JSON.parse(decodeURIComponent(escaped)) as JwtPayload
  } catch {
    return null
  }
}

/** 提前 30 秒视为过期，避免请求发出时恰好失效 */
export function isTokenExpired(token: string, bufferSeconds = 30): boolean {
  const payload = parseJwt(token)
  if (!payload?.exp) return false
  const nowSeconds = Math.floor(Date.now() / 1000)
  return payload.exp <= nowSeconds + bufferSeconds
}
