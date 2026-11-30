import { http } from './request'

export function login(payload) {
  return http.post('/user/login', payload, {
    // 登录失败是业务错误（用户名或密码错误），不要触发全局登出跳转
    skipAuthRedirect: true,
    // 错误在表单内展示，不弹 toast
    silent: true,
  })
}

export function register(payload) {
  return http.post('/user/register', payload, { silent: true })
}

export function getProfile() {
  return http.get('/user/profile')
}
