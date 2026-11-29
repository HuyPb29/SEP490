import api from './index'

const path = '/owner/long-term-discounts'
export async function listLongTermDiscounts(locationId, signal) {
  const { data } = await api.get(path, { locationId, signal })
  return data.data
}
export function saveLongTermDiscount(locationId, current, settings, active) {
  return current
    ? api.patch(`${path}/${current.id}`, { version: current.version, settings, active }, { locationId })
    : api.post(path, settings, { locationId })
}
