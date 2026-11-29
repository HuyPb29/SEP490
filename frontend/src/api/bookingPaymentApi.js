import api, { getAllPages } from './index'
import { withBookingDeadlines } from './bookingHistory'

const targets = {
  booking: '/bookings',
  package: '/booking-packages',
  reschedule: '/reschedule-requests',
}

// Adapter dùng chung ba target: booking gốc, package và yêu cầu đổi lịch; không trộn ID giữa các target.
// Đọc target rồi Payment là hai HTTP request, có thể nhận snapshot khác thời điểm.
// Nếu target còn chờ mà Payment đã CONFIRMED/REJECTED, ưu tiên trạng thái cuối để UI không mở gửi tiền lại.
export async function loadPayment({ kind, id }, signal, refreshed = false) {
  const path = `${targets[kind]}/${id}`
  const { data } = await api.get(path, { signal })
  const detail = withBookingDeadlines(data.data, data.timestamp)
  const paymentPath = kind === 'reschedule' && detail.extraAmount > 0 && detail.status !== 'PENDING_PAYMENT'
    ? `${path}/payment`
    : kind !== 'reschedule' && detail.paymentId
      ? `/payments/${detail.paymentId}`
      : null
  const paymentResponse = paymentPath ? (await api.get(paymentPath, { signal })).data : null
  const payment = paymentResponse && withBookingDeadlines(paymentResponse.data, paymentResponse.timestamp)
  const waiting = ['HOLDING', 'PENDING_PAYMENT', 'AWAITING_CONFIRMATION', 'RESUBMIT_REQUESTED'].includes(detail.status)
  const status = waiting && payment?.status === 'REJECTED'
    ? (kind === 'reschedule' ? 'REJECTED' : 'PAYMENT_REJECTED')
    : waiting && payment?.status === 'CONFIRMED'
      ? (kind === 'reschedule' ? 'APPROVED' : 'CONFIRMED') : detail.status
  const resubmitting = waiting && status === detail.status
    && (payment?.status ?? detail.status) === 'RESUBMIT_REQUESTED'
  const awaiting = status === 'AWAITING_CONFIRMATION' && !resubmitting
  const canPay = status === (kind === 'reschedule' ? 'PENDING_PAYMENT' : 'HOLDING')
    || (resubmitting && Boolean(payment?.id ?? detail.paymentId))
  const result = {
    code: detail.bookingCode || (kind === 'reschedule' ? `Đổi lịch #${id}`
      : detail.packageType === 'DAY' ? `Đơn #${id}` : `Gói #${id}`),
    bookingId: kind === 'reschedule' ? detail.bookingId : kind === 'package' ? detail.sessions?.[0]?.id : id,
    status,
    paymentStatus: payment?.status ?? detail.paymentStatus,
    amount: detail.extraAmount ?? detail.finalAmount,
    awaiting,
    canPay,
    paymentId: payment?.id ?? detail.paymentId,
    resubmitting,
    deadlineMs: resubmitting
      ? (payment?.resubmitDeadline ? payment.resubmitDeadlineMs : detail.resubmitDeadlineMs)
      : detail.holdDeadlineMs,
    approveDeadline: kind === 'reschedule' ? detail.approveDeadline : null,
    reason: payment?.resubmitReason ?? detail.resubmitReason,
    resubmitsLeft: payment?.resubmitsLeft ?? detail.resubmitsLeft ?? detail.remainingResubmissions,
    receivedAmount: payment?.receivedAmount,
    rejectReason: payment?.rejectReason,
    receiptNo: payment?.receiptNo ?? detail.receiptNo,
    confirmedAt: payment?.confirmedAt,
    submittedAt: payment?.submittedAt,
  }
  if (!canPay) return result
  try {
    const { data } = await api.get(`${path}/payment-instructions`, { signal })
    const instructions = withBookingDeadlines(data.data, data.timestamp)
    return {
      ...result, instructions, amount: instructions.amountDue,
      deadlineMs: !resubmitting && Number.isFinite(instructions.holdDeadlineMs)
        ? instructions.holdDeadlineMs : result.deadlineMs,
    }
  } catch (cause) {
    const message = cause.response?.data?.message || ''
    if (message.includes('MSG33') || message.includes('MSG52')) {
      return { ...result, status: 'EXPIRED', canPay: false }
    }
    if (cause.response?.status === 409) {
      const { data: { data: current } } = await api.get(path, { signal })
      if (current.status !== detail.status && !refreshed) return loadPayment({ kind, id }, signal, true)
    }
    throw cause
  }
}

export async function isLatePaymentEligible(bookingId, paymentId, signal) {
  const { data } = await api.get('/complaints/late-payment-eligibility', {
    params: { bookingId, paymentId }, signal,
  })
  return data.data
}

// FormData gửi file thật; trường phải tên proof để khớp @RequestPart ở controller.
// Lần đầu gửi tới target/{id}/payments, lần bổ sung gửi tới payment/{paymentId}/resubmit.
// Gửi ảnh thành công là chờ duyệt, chưa phải thanh toán CONFIRMED.
export async function submitPaymentProof({ kind, id }, payment, proof) {
  const body = new FormData()
  body.append('proof', proof)
  const paymentResource = kind === 'reschedule' ? 'reschedule-payments' : 'payments'
  const path = payment.resubmitting
    ? `/${paymentResource}/${payment.paymentId}/resubmit`
    : `${targets[kind]}/${id}/payments`
  const { data } = await api.post(path, body)
  return data.data
}

export async function loadPaymentImage(path, signal) {
  if (!path?.startsWith('/api/') || path.includes('\\')) throw new Error('Đường dẫn ảnh không hợp lệ.')
  const { data } = await api.get(path.slice('/api'.length), { responseType: 'blob', signal })
  return data
}

export async function getReschedulePaymentDetail(paymentId, signal) {
  const { data } = await api.get(`/reschedule-payments/${paymentId}`, { signal })
  return data.data
}

export async function listPendingReschedulePayments(signal) {
  const { data } = await api.get('/staff/reschedule-payments', { signal, params: { status: 'AWAITING_CONFIRMATION' } })
  return data.data
}

export async function getStaffReschedulePaymentDetails(paymentId, signal) {
  const { data } = await api.get('/staff/reschedule-payments/' + paymentId, { signal })
  return data.data
}

export async function decideReschedulePayment(paymentId, decision, payload) {
  const { data } = await api.post(`/staff/reschedule-payments/${paymentId}/${decision}`, payload)
  return data.data
}

export async function listPendingStaffBookingPayments(signal) {
  return getAllPages('/staff/payments', { signal });
}

export async function getStaffBookingPaymentDetails(paymentId, signal) {
  const { data } = await api.get('/staff/payments/' + paymentId, { signal });
  return data.data;
}

export async function getStaffBookingProofImage(paymentId, proofId, signal) {
  return loadPaymentImage('/api/payments/' + paymentId + '/proofs/' + proofId + '/image', signal);
}

export async function decideStaffBookingPayment(paymentId, decision, payload) {
  const path = '/staff/payments/' + paymentId + '/' + decision;
  const { data } = await api.post(path, payload);
  return data.data;
}
