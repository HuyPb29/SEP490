import { useCallback } from 'react'
import { loadOwnerRefund, loadOwnerRefunds, recordOwnerRefund } from '../api/ownerApi'
import { useResource } from './useResource'

export function useOwnerRefunds() {
  return useResource(loadOwnerRefunds)
}

// id đổi → useCallback đổi loader → useResource tải đúng hồ sơ mới và hủy request cũ.
// record chỉ ghi nhận khoản đã hoàn; caller cập nhật chi tiết/danh sách từ response sau thành công.
export function useOwnerRefund(id) {
  const load = useCallback((signal) => loadOwnerRefund(id, signal), [id])
  const refund = useResource(load, id)
  return { ...refund, record: (form) => recordOwnerRefund(id, form) }
}
