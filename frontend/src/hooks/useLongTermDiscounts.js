import { useCallback } from 'react'
import { useResource } from './useResource'
import { listLongTermDiscounts, saveLongTermDiscount } from '../api/longTermDiscountApi'

export function useLongTermDiscounts(locationId) {
  const load = useCallback(signal => listLongTermDiscounts(locationId, signal), [locationId])
  const discounts = useResource(load, locationId)
  return { discounts, save: (current, settings, active) => saveLongTermDiscount(locationId, current, settings, active) }
}
