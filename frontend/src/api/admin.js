import { http } from './request'

export function listAllMovies() {
  return http.get('/admin/movie/list')
}

export function createMovie(payload) {
  return http.post('/admin/movie', payload)
}

export function updateMovie(id, payload) {
  return http.put(`/admin/movie/${id}`, payload)
}

export function updateMovieStatus(id, status) {
  return http.patch(`/admin/movie/${id}/status`, null, { params: { status } })
}

export function listCinemas() {
  return http.get('/admin/cinema/list')
}

export function listAdminSchedules(params = {}) {
  return http.get('/admin/schedule/list', { params })
}

export function createSchedule(payload) {
  return http.post('/admin/schedule', payload)
}

export function updateSchedule(id, payload) {
  return http.put(`/admin/schedule/${id}`, payload)
}

export function updateScheduleStatus(id, status) {
  return http.patch(`/admin/schedule/${id}/status`, null, { params: { status } })
}

export function listRoles() {
  return http.get('/admin/role/list')
}

export function listAdminUsers(keyword = '') {
  return http.get('/admin/user/list', {
    params: keyword ? { keyword } : {},
  })
}

export function assignUserRoles(userId, roleCodes) {
  return http.put(`/admin/user/${userId}/roles`, { roleCodes })
}
