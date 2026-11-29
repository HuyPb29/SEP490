import {
  applyVoucherApi,
  createBookingApi,
  createBookingPackageApi,
  createBookingReviewApi,
  createDayOrderApi,
  createRescheduleApi,
  getAffectedBookingApi,
  getBookingDetailApi,
  getCheckoutVouchers,
  getLocationCourtsApi,
  getMyAffectedBookingsApi,
  getMyBookingsApi,
  getMyOwnedTeams,
  getMyPointsAtFacility,
  getPackageDetailApi,
  getPackageSessionsApi,
  getRescheduleDeadlineApi,
  getRescheduleRequestsApi,
  previewBookingApi,
  previewBookingPackageApi,
  previewDayOrderApi,
  previewRescheduleApi,
  submitAffectedChoiceApi,
} from '../api/bookingApi';
import { getVenueSchedule } from '../api/facilityApi';
import {
  decideReschedulePayment,
  decideStaffBookingPayment,
  getReschedulePaymentDetail,
  getStaffBookingPaymentDetails,
  getStaffBookingProofImage,
  getStaffReschedulePaymentDetails,
  isLatePaymentEligible,
  listPendingReschedulePayments,
  listPendingStaffBookingPayments,
  loadPayment,
  loadPaymentImage,
  submitPaymentProof,
} from '../api/bookingPaymentApi';

// Các hook dưới chỉ cung cấp nhóm action ổn định; bản thân chúng không fetch, giữ state hay cache.
// Theo dõi F5: MyBookingsPage → useBookingActions → bookingApi → controller/reschedule → service/reschedule.
// Theo dõi phụ thu: usePaymentActions → bookingPaymentApi → ReschedulePaymentController.
const BOOKING_ACTIONS = Object.freeze({
  getMyPointsAtFacility,
  getMyOwnedTeams,
  getCheckoutVouchers,
  applyVoucher: applyVoucherApi,
  applyVoucherApi,
  previewBooking: previewBookingApi,
  previewBookingApi,
  createBooking: createBookingApi,
  createBookingApi,
  previewDayOrder: previewDayOrderApi,
  previewDayOrderApi,
  createDayOrder: createDayOrderApi,
  createDayOrderApi,
  previewBookingPackage: previewBookingPackageApi,
  previewBookingPackageApi,
  createBookingPackage: createBookingPackageApi,
  createBookingPackageApi,
  getMyBookings: getMyBookingsApi,
  getMyBookingsApi,
  getBookingDetail: getBookingDetailApi,
  getBookingDetailApi,
  getPackageDetail: getPackageDetailApi,
  getPackageDetailApi,
  getPackageSessions: getPackageSessionsApi,
  getPackageSessionsApi,
  createBookingReview: createBookingReviewApi,
  createBookingReviewApi,
  getRescheduleDeadline: getRescheduleDeadlineApi,
  getRescheduleDeadlineApi,
  getRescheduleRequests: getRescheduleRequestsApi,
  getRescheduleRequestsApi,
  getMyAffectedBookings: getMyAffectedBookingsApi,
  getMyAffectedBookingsApi,
  getAffectedBooking: getAffectedBookingApi,
  getAffectedBookingApi,
  submitAffectedChoice: submitAffectedChoiceApi,
  submitAffectedChoiceApi,
  previewReschedule: previewRescheduleApi,
  previewRescheduleApi,
  createReschedule: createRescheduleApi,
  createRescheduleApi,
  getLocationCourts: getLocationCourtsApi,
  getLocationCourtsApi,
  getVenueSchedule,
});

const PAYMENT_ACTIONS = Object.freeze({
  loadPayment,
  loadPaymentImage,
  submitPaymentProof,
  isLatePaymentEligible,
  getReschedulePaymentDetail,
  listPendingReschedulePayments,
  getStaffReschedulePaymentDetails,
  decideReschedulePayment,
  listPendingStaffBookingPayments,
  getStaffBookingPaymentDetails,
  getStaffBookingProofImage,
  decideStaffBookingPayment,
});

export function useBookingActions() {
  return BOOKING_ACTIONS;
}

export function usePaymentActions() {
  return PAYMENT_ACTIONS;
}
