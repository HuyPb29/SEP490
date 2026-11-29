import axios from 'axios'
import { clearSession, getSavedUser, getToken, getSelectedLocation } from './session'

const api = axios.create({ baseURL: '/api' })

// Cửa chung FE → BE: baseURL đã là /api, module nghiệp vụ chỉ truyền /auth/login, /bookings, ...
// Interceptor gắn JWT và X-Location-Id của Owner. Header chọn phạm vi, BE vẫn phải kiểm ownership tài nguyên.
api.interceptors.request.use((request) => {
  const token = request.skipAuth ? null : getToken()
  if (token) {
    request.headers.set('Authorization', `Bearer ${token}`)
    const selectedLocation = request.locationId ?? getSelectedLocation()
    const isAdminRoute = String(request.url || '').startsWith('/admin')
    if (!isAdminRoute && getSavedUser()?.role_code === 'owner' && selectedLocation && !request.headers.has('X-Location-Id')) {
      request.headers.set('X-Location-Id', String(selectedLocation))
    }
  }
  return request
})

api.interceptors.response.use((response) => {
  const readOnlyPost = /\/(preview|summary|check)$/.test(response.config.url || '');
  if (response.config.method && response.config.method.toLowerCase() !== 'get' && !readOnlyPost) window.dispatchEvent(new Event('bms-data-changed'));
  return response;
}, (error) => {
  // Chỉ xóa phiên nếu request lỗi dùng đúng token HIỆN TẠI.
  // Response 401 đến trễ của phiên cũ không được làm người vừa đăng nhập lại bị thoát lần nữa.
  const token = getToken()
  if (token && error.response?.status === 401 &&
      error.config?.headers?.get?.('Authorization') === `Bearer ${token}`) {
    clearSession()
    if (error.config?.url !== '/auth/logout') window.dispatchEvent(new Event('bms-session-expired'))
  }
  return Promise.reject(error)
})

export async function getAllPages(path, config = {}, mapItem) {
  const entries = []
  let page = 0
  let totalPages
  do {
    const { data } = await api.get(path, { ...config, params: { ...config.params, page, size: 50 } })
    const receivedAt = Date.now()
    const items = data.data.content
    entries.push(...(mapItem ? items.map((item) => mapItem(item, data.timestamp, receivedAt)) : items))
    totalPages = data.data.totalPages
    page += 1
  } while (page < totalPages)
  return entries
}

/** Token của phiên đăng nhập hiện tại (xem session.js). */
export function getAccessToken() {
  return getToken()
}

/** Câu báo lỗi để hiện cho người dùng: ưu tiên message của backend (ApiResponse.message). */
export function apiErrorMessage(err, fallback = 'Đã có lỗi xảy ra. Vui lòng thử lại.') {
  const data = err?.response?.data
  if (data?.errors && typeof data.errors === 'object' && !/^MSG\d+$/.test(data.errors.code)) {
    const first = Object.values(data.errors)[0]
    if (first) return String(first)
  }
  if (data?.message && data.message !== 'No message available') return data.message
  if (err?.response?.status === 401) return 'Vui lòng đăng nhập lại.'
  if (err?.response?.status === 403) return 'Bạn không có quyền thực hiện thao tác này.'
  return err?.message || fallback
}

/**
 * Ảnh cần đăng nhập (QR thanh toán, ảnh chứng từ) không mở được bằng <img src> vì thiếu header
 * Authorization: tải bằng axios rồi trả object URL để gắn vào <img>. Bên gọi tự revoke khi không dùng.
 */
export async function fetchProtectedImage(url) {
  const res = await api.get(url.replace(/^\/api/, ''), { responseType: 'blob' })
  return URL.createObjectURL(res.data)
}

export default api
