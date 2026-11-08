import { http } from './request'
import type {
  LoginRequest,
  LoginResponse,
  ProfileResponse,
  RegisterRequest,
} from '@/types/api'

export function login(payload: LoginRequest): Promise<LoginResponse> {
  return http.post<LoginResponse>('/user/login', payload, {
    // 登录失败是业务错误（用户名或密码错误），不要触发全局登出跳转
    skipAuthRedirect: true,
    // 错误在表单内展示，不弹 toast
    silent: true,
  })
}

export function register(payload: RegisterRequest): Promise<number> {
  return http.post<number>('/user/register', payload, { silent: true })
}

export function getProfile(): Promise<ProfileResponse> {
  return http.get<ProfileResponse>('/user/profile')
}
