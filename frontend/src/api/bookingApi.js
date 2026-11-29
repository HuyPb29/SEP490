import { enrichHistoryEntry, withBookingDeadlines } from './bookingHistory';
import api, { getAllPages } from './index';

export function toMinutes(time) {
  if (!time) return 0;
  const [hours, minutes] = time.split(':').map(Number);
  return hours * 60 + minutes;
}

export function toTimeLabel(minutes) {
  const hh = String(Math.floor(minutes / 60)).padStart(2, '0');
  const mm = String(minutes % 60).padStart(2, '0');
  return `${hh}:${mm}`;
}

// F6: ví điểm gắn với địa điểm; lấy đúng balance.locationId, chưa có ví thì UI hiển thị 0 điểm.
export async function getMyPointsAtFacility(locationId) {
  const balances = await getAllPages('/me/loyalty-balances');
  return balances.find((balance) => balance.locationId === Number(locationId))?.pointBalance ?? 0;
}

export async function getMyOwnedTeams() {
  const { data } = await api.get('/me/teams');
  return (data.data || [])
    .filter((team) => team.captain)
    .map((team) => ({ ...team, team_id: team.id, team_name: team.name }));
}

const venueDate = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Ho_Chi_Minh' });

export function voucherGrantState({ voucher, grantStatus, expiresAt }, now = new Date()) {
  if (grantStatus !== 'AVAILABLE') return grantStatus;
  const day = venueDate.format(now);
  const expiry = expiresAt && Date.parse(/Z$|[+-]\d{2}:\d{2}$/.test(expiresAt) ? expiresAt : expiresAt + '+07:00');
  if (voucher.status === 'EXPIRED' || (voucher.validTo && voucher.validTo < day) || (expiry && expiry <= now.getTime())) return 'EXPIRED';
  if ((voucher.status && !['PUBLISHED', 'STOPPED'].includes(voucher.status)) || (voucher.validFrom && voucher.validFrom > day)) return 'UNAVAILABLE';
  return 'AVAILABLE';
}

export async function getCheckoutVouchers(locationId, signal) {
  const [publicVouchers, grants] = await Promise.all([
    getAllPages('/locations/' + locationId + '/vouchers', { signal }),
    getAllPages('/me/vouchers', { signal }),
  ]);
  const now = new Date();
  return {
    publicVouchers,
    grants: grants.filter((grant) =>
      grant.voucher.locationId === locationId && voucherGrantState(grant, now) === 'AVAILABLE'
    ),
  };
}

export async function applyVoucherApi({ locationId, orderAmount, selection }, signal) {
  const { data } = await api.post('/vouchers/check', { locationId, orderAmount, selection }, { signal });
  return data.data;
}

// Ghép voucher công khai (code) và phiếu cá nhân (grantId), rồi nhờ BE check từng lựa chọn.
// Chia nhóm tối đa 5 request song song; 400/404/409 loại voucher không dùng được, lỗi mạng/khác phải nổi lên UI.
// Đây vẫn chỉ là báo giá: check không giữ lượt; lúc tạo booking BE còn consume và kiểm lại trong khóa.
export async function getEligibleCheckoutVouchers(locationId, orderAmount, signal) {
  const { publicVouchers, grants } = await getCheckoutVouchers(Number(locationId), signal);
  const eligible = [];
  const candidates = [
    ...grants.map(({ grantId, voucher, expiresAt }) => ({
      key: 'grant-' + grantId, selection: { grantId }, voucher, expiresAt,
    })),
    ...publicVouchers.map((voucher) => ({
      key: 'code-' + voucher.id, selection: { code: voucher.code }, voucher,
    })),
  ].filter(({ voucher }) => orderAmount >= Number(voucher.minOrderAmount ?? 0));

  // Kiểm tra cả đối tượng và lượt dùng cá nhân qua cùng API mà bước áp voucher sử dụng.
  for (let index = 0; index < candidates.length; index += 5) {
    const checked = await Promise.all(candidates.slice(index, index + 5).map(async (candidate) => {
      try {
        const quote = await applyVoucherApi({ locationId, orderAmount, selection: candidate.selection }, signal);
        return { ...candidate, ...quote };
      } catch (error) {
        if (error.response?.status === 400 || error.response?.status === 404 || error.response?.status === 409) return null;
        throw error;
      }
    }));
    eligible.push(...checked.filter(Boolean));
  }
  return eligible;
}

export async function previewBookingApi(payload, signal) {
  const { data } = await api.post('/bookings/summary', payload, { signal });
  return data.data;
}

export async function createBookingApi(payload) {
  const { data } = await api.post('/bookings', payload);
  return data.data;
}

export async function previewBookingPackageApi(payload, signal) {
  const { data } = await api.post('/booking-packages/preview', payload, { signal });
  return data.data;
}

export async function previewDayOrderApi(payload, signal) {
  const { data } = await api.post('/booking-orders/preview', payload, { signal });
  return data.data;
}

export async function createDayOrderApi(payload) {
  const { data } = await api.post('/booking-orders', payload);
  return data.data;
}

export async function createBookingPackageApi(payload) {
  const { data } = await api.post('/booking-packages', payload);
  return data.data;
}

// UC18: Tải lên ảnh chứng từ chuyển khoản cho đơn đặt sân
export async function uploadPaymentProofApi({ bookingId, file }) {
  if (!file) {
    const msg = 'Vui lòng đính kèm ảnh chứng từ thanh toán. (MSG106)';
    const err = new Error(msg);
    err.response = { data: { code: 'MSG106', message: msg } };
    throw err;
  }
  const formData = new FormData();
  formData.append('proof', file);
  const { data } = await api.post(`/bookings/${bookingId}/payments`, formData);
  return data.data;
}

const bookingLabels = {
  holding: 'Đang giữ chỗ',
  awaiting_confirmation: 'Chờ xác nhận',
  resubmit_requested: 'Chờ bổ sung chứng từ',
  confirmed: 'Đã xác nhận',
  in_use: 'Đang chơi',
  completed: 'Đã hoàn tất',
  expired: 'Hết hạn',
  payment_rejected: 'Thanh toán bị từ chối',
  cancelled_by_facility: 'Sân hủy',
};

function bookingCard(item, packageId) {
  const status = item.status.toLowerCase();
  return {
    booking_id: item.id,
    booking_code: item.bookingCode,
    booking_type: packageId ? 'session' : 'single',
    package_id: packageId,
    location_id: item.locationId,
    facility_name: item.locationName,
    court_id: item.courtId,
    court_name: item.courtName,
    booking_date: item.playDate,
    start_time: item.startTime,
    end_time: item.endTime,
    time_range: item.startTime + ' – ' + item.endTime,
    hold_deadline_ms: item.holdDeadlineMs,
    final_amount: item.finalAmount,
    reschedule_surcharge: item.rescheduleSurcharge ?? 0,
    total_amount: item.totalAmount ?? Number(item.finalAmount || 0) + Number(item.rescheduleSurcharge || 0),
    created_at: item.createdAt,
    status,
    status_name: bookingLabels[status] || item.status,
    can_review: item.canReview === true,
    reschedule: item.reschedule,
    reschedule_changes: item.rescheduleChanges ?? [],
  };
}

export async function getMyBookingsApi() {
  const [bookings, packages] = await Promise.all([
    getAllPages('/me/bookings', {}, withBookingDeadlines),
    getAllPages('/me/booking-packages', {}, withBookingDeadlines),
  ]);
  const entries = [
    ...bookings.map((item) => bookingCard(item)),
    ...packages.map((item) => {
      const status = item.status.toLowerCase();
      return {
        booking_id: item.id,
        booking_code: (item.packageType === 'DAY' ? 'Đơn #' : 'Gói #') + item.id,
        single_order: item.packageType === 'DAY',
        booking_type: 'package',
        facility_name: item.locationName,
        court_name: item.sessionCount + (item.packageType === 'DAY' ? ' sân/khung giờ' : ' buổi'),
        booking_date: item.startDate,
        time_range: item.startDate === item.endDate ? item.startDate : item.startDate + ' – ' + item.endDate,
        hold_deadline_ms: item.holdDeadlineMs,
        day_sessions: item.daySessions?.map((session) => bookingCard(session, item.id)) ?? [],
        final_amount: item.finalAmount,
        reschedule_surcharge: item.rescheduleSurcharge ?? 0,
        total_amount: item.totalAmount ?? Number(item.finalAmount || 0) + Number(item.rescheduleSurcharge || 0),
        created_at: item.createdAt,
        status,
        status_name: bookingLabels[status] || item.status,
        reschedule_changes: item.rescheduleChanges ?? [],
      };
    }),
  ];
  return Promise.all(entries.map(enrichHistoryEntry));
}

export async function getBookingDetailApi(bookingId) {
  const { data } = await api.get('/bookings/' + bookingId);
  return data.data;
}

export async function getPackageDetailApi(packageId) {
  const { data } = await api.get('/booking-packages/' + packageId);
  const receivedAt = Date.now();
  return {
    ...data.data,
    sessions: data.data.sessions?.map((item) => withBookingDeadlines(item, data.timestamp, receivedAt)),
  };
}

export async function getPackageSessionsApi(packageId) {
  const data = await getPackageDetailApi(packageId);
  return data.sessions.map((item) => ({
    ...bookingCard(item, packageId), single_order: data.packageType === 'DAY',
  }));
}

export async function createBookingReviewApi(bookingId, { rating, comment }) {
  const { data } = await api.post('/bookings/' + bookingId + '/reviews', {
    rating: Number(rating),
    comment: comment?.trim() || null,
  });
  return data;
}

export async function getRescheduleDeadlineApi(bookingId) {
  const { data } = await api.get('/bookings/' + bookingId + '/reschedule-deadline');
  return data.data;
}

export async function getRescheduleRequestsApi(bookingId, signal) {
  const { data } = await api.get('/bookings/' + bookingId + '/reschedule-requests', { signal });
  return data.data;
}

// UC22: Booking bị ảnh hưởng do sân hủy, bảo trì, tắt sân hoặc đổi giờ (GET /api/me/affected-bookings)
export async function getMyAffectedBookingsApi(signal) {
  const { data } = await api.get('/me/affected-bookings', { signal });
  return data.data;
}

// UC22: Player chọn hoàn tiền hoặc điểm bồi hoàn; đổi slot miễn phí cần gửi kèm slot mới
export async function getAffectedBookingApi(id) {
  const { data } = await api.get('/affected-bookings/' + id);
  return data.data;
}

// choice dùng enum BE: RESCHEDULE/REFUND/POINTS. Chỉ RESCHEDULE cần thêm slot đích.
// FE không tự quyết số điểm/tiền bồi hoàn; server trả lựa chọn thực tế, kể cả POINTS mặc định khi quá giờ.
export async function submitAffectedChoiceApi(affectedId, choice, slot = null) {
  const body = slot ? { choice, slot } : { choice };
  const { data } = await api.post('/affected-bookings/' + affectedId + '/submit-choice', body);
  return data.data;
}

// UC21: Xem trước chênh lệch giá khi đổi lịch (POST /api/bookings/{id}/reschedule-requests/preview)
export async function previewRescheduleApi(bookingId, slot, signal) {
  const { data } = await api.post('/bookings/' + bookingId + '/reschedule-requests/preview', slot, { signal });
  return data.data;
}

// UC21: Xác nhận tạo yêu cầu đổi lịch (POST /api/bookings/{id}/reschedule-requests)
export async function createRescheduleApi(bookingId, slot) {
  const { data } = await api.post('/bookings/' + bookingId + '/reschedule-requests', slot);
  return data.data;
}

// Lấy danh sách sân hoạt động của cơ sở để chọn slot đổi lịch (GET /api/locations/{locationId}/courts)
export async function getLocationCourtsApi(locationId, signal) {
  const { data } = await api.get('/locations/' + locationId + '/courts', { signal });
  return (data.data || []).map((court) => ({
    ...court,
    court_id: court.id,
    court_name: court.name,
  }));
}

// UC21 / FR90: Giữ kèo theo giờ mới sau khi đổi lịch (POST /api/matches/{id}/keep-after-reschedule)
export async function keepMatchAfterRescheduleApi(matchId) {
  const { data } = await api.post('/matches/' + matchId + '/keep-after-reschedule');
  return data.data;
}

// UC21 / FR90: Hủy kèo sau khi đổi lịch (POST /api/matches/{id}/cancel)
export async function cancelMatchApi(matchId) {
  const { data } = await api.post('/matches/' + matchId + '/cancel');
  return data.data;
}
