import type { Router } from 'vue-router'

/**
 * request.ts 需要在 401 时跳登录页，但直接 import router 会形成
 * router → store → api → request → router 的循环依赖。
 * 这里只持有一个由 main.ts 注入的实例，类型导入不会产生运行时依赖。
 */
let routerRef: Router | null = null

export function setRouter(router: Router): void {
  routerRef = router
}

/** 只允许站内路径，防止 ?redirect=//evil.com 这类开放重定向 */
export function isSafeRedirect(path: string | null | undefined): path is string {
  return !!path && path.startsWith('/') && !path.startsWith('//')
}

export function redirectToLogin(redirect?: string): void {
  const query = isSafeRedirect(redirect)
    ? `?redirect=${encodeURIComponent(redirect)}`
    : ''
  const target = `/login${query}`

  if (routerRef) {
    void routerRef.replace(target)
  } else {
    window.location.href = target
  }
}
