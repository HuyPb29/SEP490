export const checkoutPointPercent = 50;
export const defaultPointRedemptionValue = 500;

// Ví dụ sau voucher còn 120.000đ, 500đ/điểm: trần 50% = 60.000đ = 120 điểm, còn phải chặn theo số dư.
// Đây là công thức phục vụ UI; LoyaltyPointService.preview/redeem kiểm lại bằng BigDecimal ở BE.
export function checkoutPointLimit(afterVoucher, balance, pointValue) {
  const discountLimit = afterVoucher * checkoutPointPercent / 100;
  return Math.max(0, Math.min(balance, Math.floor(discountLimit / pointValue)));
}

// 0 là không dùng điểm. Nếu dùng, phải là số nguyên, giảm ít nhất 1.000đ, đủ số dư và không vượt trần.
export function pointInputError(points, balance, limit, pointValue) {
  if (points === 0) return '';
  if (!Number.isInteger(points) || points * pointValue < 1000 || points > balance) {
    return 'Mỗi lần dùng điểm phải giảm ít nhất 1.000 đồng và không vượt số dư. (MSG37)';
  }
  return points > limit ? `Bạn được dùng tối đa ${limit} điểm cho khoản thanh toán này. (MSG38)` : '';
}

export function checkoutRewardErrorField(message) {
  if (!message) return null;
  if (/MSG3[45]|^Mã giảm giá.*MSG108/.test(message)) return 'voucher';
  if (/MSG3[78]|MSG40|^Số điểm.*MSG108/.test(message)) return 'points';
  return null;
}
