import { test, expect } from '@playwright/test'

const day = offset => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Ho_Chi_Minh' }).format(new Date(Date.now() + offset * 86400000))
const event = { id: 71, locationId: 1, name: 'Ngày lễ kiểm thử', code: 'HOLIDAY', source: 'CAMPAIGN', targetGroup: 'ALL_PLAYERS',
  discountType: 'AMOUNT', discountValue: 10000, minOrderAmount: 50000, validFrom: day(0), validTo: day(7),
  maxUsesPerPlayer: 2, maxTotalUses: 10, usedCount: 3, budget: 100000, budgetUsed: 30000, status: 'PUBLISHED', version: 4 }

async function setup(page, initial = []) {
  let items = initial
  const calls = { writes: [], fail: false }
  await page.addInitScript(() => {
    localStorage.setItem('bms_access_token', 'event-voucher-fixture')
    localStorage.setItem('bms_user_info', JSON.stringify({ user_id: 1, role_code: 'owner', full_name: 'Kiểm thử sự kiện', phone_number: '0901234567' }))
    sessionStorage.setItem('bms_selected_location', '1')
  })
  await page.route('**/*', async route => {
    const req = route.request(), url = new URL(req.url()), path = url.pathname
    if (!/^(127\.0\.0\.1|localhost)$/.test(url.hostname)) return route.abort()
    if (!path.startsWith('/api/')) return route.continue()
    let data = []
    if (req.method() !== 'GET') {
      const payload = req.postDataJSON()
      calls.writes.push({ path, payload, location: req.headers()['x-location-id'] })
      if (calls.fail) return route.fulfill({ status: 503, json: { success: false, message: 'Không lưu được voucher sự kiện kiểm thử.' } })
      if (path === '/api/owner/vouchers') { data = { ...event, ...payload, status: 'DRAFT' }; items = [data] }
      else if (path.endsWith('/publish')) { data = { ...items[0], status: 'PUBLISHED' }; items = [data] }
      else if (path.endsWith('/campaign-limits')) { data = { ...items[0], ...payload, version: 5 }; items = [data] }
      else if (path === '/api/owner/vouchers/71') { data = { ...items[0], ...payload.voucher, version: 5 }; items = [data] }
      else return route.fulfill({ status: 400, json: { success: false, message: 'Unexpected mutation' } })
    } else if (path === '/api/owner/locations') data = [{ id: 1, name: 'Sân kiểm thử', status: 'ACTIVE' }]
    else if (path === '/api/owner/vouchers') data = { content: items, totalPages: 1 }
    else if (path.includes('notifications')) data = path.endsWith('unread-count') ? 0 : { content: [], totalPages: 0 }
    else if (path.includes('/realtime/')) return route.fulfill({ contentType: 'text/event-stream', body: '\n' })
    return route.fulfill({ json: { success: true, data } })
  })
  await page.goto('/owner/workspace?tab=rewards')
  return calls
}

async function createForm(page) {
  await page.getByRole('button', { name: 'Tạo voucher sự kiện', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: 'Tạo voucher sự kiện/ngày lễ', exact: true })
  await dialog.getByLabel('Tên phiếu ưu đãi', { exact: true }).fill(event.name)
  await dialog.getByLabel('Mức giảm (đồng)', { exact: true }).fill('10000')
  await dialog.locator('input[data-field-label="Từ ngày"]').fill(day(1), { force: true })
  await dialog.locator('input[data-field-label="Đến ngày"]').fill(day(7), { force: true })
  await dialog.getByLabel(/^Đơn tối thiểu \(đồng\)/).fill('50000')
  await dialog.getByLabel(/^Mã phiếu ưu đãi/).fill('HOLIDAY')
  await dialog.getByLabel('Lượt dùng mỗi người', { exact: true }).fill('2')
  await dialog.getByLabel(/^Ngân sách \(đồng\)/).fill('100000')
  return dialog
}

for (const width of [1366, 360, 320]) test.describe(`Voucher sự kiện ${width}px`, () => {
  test.use({ viewport: { width, height: 900 } })
  test('Owner nhập tổng lượt rõ ràng, kiểm tra biên và giữ dữ liệu khi API lỗi', async ({ page }) => {
    const calls = await setup(page), dialog = await createForm(page)
    const total = dialog.getByLabel(/^Tổng lượt dùng của chiến dịch/)
    await expect(total).toHaveValue('')
    for (const value of ['', '0', '1.5']) {
      await total.fill(value)
      await dialog.getByRole('button', { name: 'Tạo và phát hành', exact: true }).click()
      expect(calls.writes).toHaveLength(0)
    }
    await total.fill('10')
    calls.fail = true
    await dialog.getByRole('button', { name: 'Tạo và phát hành', exact: true }).click()
    await expect(dialog.getByText('Không lưu được voucher sự kiện kiểm thử.', { exact: true })).toBeVisible()
    await expect(total).toHaveValue('10')
    await expect(dialog.locator('input[data-field-label="Từ ngày"]')).toHaveValue(day(1))
    calls.fail = false
    await dialog.getByRole('button', { name: 'Tạo và phát hành', exact: true }).click()
    await expect(dialog).toHaveCount(0)
    expect(calls.writes[1]).toMatchObject({ location: '1', payload: { maxUsesPerPlayer: 2, maxTotalUses: 10, budget: 100000, minOrderAmount: 50000, validFrom: day(1), validTo: day(7) } })
    await expect(page.getByRole('region', { name: 'Voucher sự kiện/ngày lễ', exact: true })).toContainText('Chưa bắt đầu')
  })
  test('hiển thị thời gian và hạn mức còn lại, bố cục không tràn màn hình', async ({ page }) => {
    await setup(page, [event, { ...event, id: 72, name: 'Sự kiện sắp tới', code: 'NEXT', validFrom: day(1) },
      { ...event, id: 73, name: 'Sự kiện đã qua', code: 'OLD', validFrom: day(-2), validTo: day(-1) }])
    const region = page.getByRole('region', { name: 'Voucher sự kiện/ngày lễ', exact: true })
    await expect(region).toContainText('Đang diễn ra')
    await expect(region).toContainText('Chưa bắt đầu')
    await expect(region).toContainText('Hết hiệu lực')
    const card = region.locator('details').filter({ has: page.locator('summary', { hasText: 'Ngày lễ kiểm thử' }) })
    await card.locator('summary').click()
    await expect(card.locator('div').filter({ has: page.locator('dt', { hasText: /^Lượt còn lại$/ }) }).first()).toContainText('7/10')
    await expect(card.locator('dl')).toContainText('70.000')
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1)).toBe(true)
    await card.scrollIntoViewIfNeeded()
    await page.screenshot({ path: test.info().outputPath('event-limits.png') })
  })
  test('bổ sung hạn mức cũ, không sửa điều kiện đã có và giữ lịch sử', async ({ page }) => {
    const calls = await setup(page, [{ ...event, maxTotalUses: null, budget: null }])
    const card = page.getByRole('region', { name: 'Voucher sự kiện/ngày lễ', exact: true }).locator('details')
    await card.locator('summary').click()
    await expect(card.getByLabel('Lượt dùng mỗi người', { exact: true })).toHaveAttribute('readonly', '')
    await expect(card.getByLabel(/^Tổng lượt dùng của chiến dịch/)).toHaveValue('')
    await card.getByLabel(/^Tổng lượt dùng của chiến dịch/).fill('10')
    await card.getByLabel('Ngân sách (đồng)', { exact: true }).fill('100000')
    await card.getByRole('button', { name: 'Lưu hạn mức chiến dịch', exact: true }).click()
    await expect(card.getByRole('heading', { name: 'Bổ sung hạn mức chiến dịch' })).toHaveCount(0)
    expect(calls.writes).toEqual([{ path: '/api/owner/vouchers/71/campaign-limits', location: '1', payload: { version: 4, maxUsesPerPlayer: 2, maxTotalUses: 10, budget: 100000 } }])
    await expect(card).toContainText('Đã dùng 3 lượt')
  })
  test('voucher vừa quá ngày được gia hạn, không hạ hạn mức dưới số đã dùng', async ({ page }) => {
    const calls = await setup(page, [{ ...event, validFrom: day(-2), validTo: day(-1) }])
    const card = page.getByRole('region', { name: 'Voucher sự kiện/ngày lễ', exact: true }).locator('details')
    await card.locator('summary').click()
    await expect(card.getByRole('heading', { name: 'Chỉnh sửa voucher', exact: true })).toBeVisible()
    await expect(card.getByLabel(/^Tổng lượt dùng của chiến dịch/)).toHaveAttribute('min', '3')
    await expect(card.getByLabel(/^Ngân sách \(đồng\)/)).toHaveAttribute('min', '30000')
    await card.locator('input[data-field-label="Từ ngày"]').fill(day(0), { force: true })
    await card.locator('input[data-field-label="Đến ngày"]').fill(day(7), { force: true })
    await card.getByRole('button', { name: 'Lưu voucher', exact: true }).click()
    await expect(card).toContainText('Đang diễn ra')
    expect(calls.writes[0]).toMatchObject({ payload: { version: 4, voucher: { maxTotalUses: 10, budget: 100000 } } })
  })
})
