import api from './index'
import { saveSession, clearSession } from './session'

const publicRequest = { skipAuth: true }

// F1: adapter đổi username_or_email của form thành trường email mà LoginRequest BE đang dùng.
// Axios response.data là ApiResponse; data.data mới là LoginResponse { token, tokenType, user }.
// saveSession phát sự kiện để AuthProvider và route guard render lại sau đăng nhập.
export async function loginApi({ username_or_email, password }) {
  const { data } = await api.post('/auth/login', { email: username_or_email.trim(), password }, publicRequest)
  saveSession(data.data)
  return data.data.user
}

export async function registerPlayerApi({ username, password, full_name, email, phone_number }) {
  const { data } = await api.post('/auth/register', {
    username: username.trim(),
    password,
    fullName: full_name.trim(),
    email: email.trim(),
    phone: phone_number.trim(),
  }, publicRequest)
  return data
}

// BE trả LoginResponse khi xác minh thành công nhưng adapter này không saveSession.
// AuthPage chủ động về tab đăng nhập; đừng suy ra cứ nhận token trong response là FE đã đăng nhập.
export async function verifyOtpApi({ email, otp_code }) {
  const { data } = await api.post('/auth/verify-email', { email, otp: otp_code }, publicRequest)
  return data
}

export async function resendOtpApi({ email, purpose = 'REGISTER' }) {
  const { data } = await api.post('/auth/resend-otp', { email, purpose }, publicRequest)
  return data
}

export async function forgotPasswordApi(email) {
  const { data } = await api.post('/auth/forgot-password', { email }, publicRequest)
  return data
}

export async function resetPasswordApi({ email, otp, newPassword }) {
  const { data } = await api.post('/auth/reset-password', { email, otp, newPassword }, publicRequest)
  return data
}

// 401 nghĩa là phiên đã không còn hợp lệ, vẫn có thể dọn local; lỗi khác được trả cho caller xử lý.
// Server logout thu hồi JWT qua tokenVersion, còn clearSession dọn trạng thái của trình duyệt này.
export async function logoutApi() {
  try {
    await api.post('/auth/logout')
  } catch (error) {
    if (error.response?.status !== 401) throw error
  }
  clearSession()
}
