import { useCallback } from 'react'
import { useResource } from './useResource'
import { listLongTermDiscounts, saveLongTermDiscount } from '../api/longTermDiscountApi'

// Ưu đãi giảm ngay cho gói nằm riêng với mốc chi tiêu tích lũy: cùng trang Owner nhưng khác API/service.
// Đổi location làm loader đổi, useResource hủy lần tải cũ để không hiển thị cấu hình sân trước.
export function useLongTermDiscounts(locationId) {
  const load = useCallback(signal => listLongTermDiscounts(locationId, signal), [locationId])
  const discounts = useResource(load, locationId)
  return { discounts, save: (current, settings, active) => saveLongTermDiscount(locationId, current, settings, active) }
}
