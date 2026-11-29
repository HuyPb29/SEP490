import { useCallback } from 'react'
import { createOwnerVoucher, loadOwnerVouchers, publishOwnerVoucher, updateOwnerVoucher, setOwnerVoucherMaxDiscount, completeOwnerVoucherLimits } from '../api/ownerApi'
import { useResource } from './useResource'

export function useVoucherCampaigns(locationId) {
  const load = useCallback((signal) => loadOwnerVouchers(locationId, signal), [locationId])
  const campaigns = useResource(load, locationId)

  // Tạo nháp và phát hành là HAI request: nháp có thể tạo thành công nhưng publish thất bại.
  // Trả published=false cùng ID để UI báo còn bản nháp, tránh hiểu toàn bộ thao tác đã rollback.
  async function create(voucher) {
    const { data } = await createOwnerVoucher(locationId, voucher)
    const id = data.data.id
    try {
      await publishOwnerVoucher(locationId, id)
      return { id, published: true }
    } catch {
      return { id, published: false }
    }
  }

  return {
    ...campaigns,
    create,
    save: (current, voucher) => updateOwnerVoucher(locationId, current, voucher),
    setMaxDiscount: (current, amount) => setOwnerVoucherMaxDiscount(locationId, current, amount),
    completeLimits: (current, limits) => completeOwnerVoucherLimits(locationId, current, limits),
    publish: (voucherId) => publishOwnerVoucher(locationId, voucherId),
  }
}
