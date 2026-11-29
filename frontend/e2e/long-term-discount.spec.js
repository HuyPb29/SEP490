import { test, expect } from '@playwright/test'

// Exercise the shared visible listbox; read the bridge only to identify an option label.
async function chooseSelect(page, label, value, scope = page) {
  const trigger = scope.getByRole('button', { name: new RegExp(label) })
  const bridge = trigger.locator('xpath=ancestor::*[@data-ui-control="select"][1]').locator('select')
  const readLabel = () => bridge.locator('option').evaluateAll((options, target) => options.find(option => option.value === target)?.textContent, value)
  await expect.poll(readLabel).toBeTruthy()
  const optionLabel = await readLabel()
  await trigger.click()
  await page.getByRole('option', { name: optionLabel, exact: true }).click()
}

const today = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Ho_Chi_Minh' }).format(new Date())
const future = offset => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Ho_Chi_Minh' }).format(new Date(Date.now() + offset * 86400000))
const offer = { id: 61, name: 'Ưu đãi dài hạn kiểm thử', minPackageAmount: 5000000, discountAmount: 200000, active: true, version: 0 }

async function setup(page, { owner = false, amount = 5000000 } = {}) {
  const calls = { created: [], submitted: [], fail: false }
  let offers = []
  await page.addInitScript(({ owner, today, first, last }) => {
    localStorage.setItem('bms_access_token', 'long-term-fixture')
    localStorage.setItem('bms_user_info', JSON.stringify({ user_id: 1, role_code: owner ? 'owner' : 'player', full_name: 'Kiểm thử ưu đãi', phone_number: '0901234567' }))
    sessionStorage.setItem('bms_selected_location', '1')
    sessionStorage.setItem('pending_package_selection', JSON.stringify({ facilityId: 1, facilityName: 'Sân kiểm thử', savedOn: today,
      request: { courtId: 111, packageType: 'CUSTOM', sessions: [first, last].map(date => ({ date, courtId: 111, startMinute: 600, endMinute: 660 })) } }))
  }, { owner, today, first: future(2), last: future(3) })
  const voucher = (id, code, discount) => ({ id, locationId: 1, code, name: code, source: 'CAMPAIGN', targetGroup: 'ALL_PLAYERS',
    discountType: 'AMOUNT', discountValue: discount, minOrderAmount: 0, status: 'PUBLISHED' })
  await page.route('**/*', async route => {
    const request = route.request(), url = new URL(request.url()), path = url.pathname
    if (!/^(127\.0\.0\.1|localhost)$/.test(url.hostname)) return route.abort()
    if (!path.startsWith('/api/')) return route.continue()
    let data = []
    if (path === '/api/owner/long-term-discounts' && request.method() === 'POST') {
      const payload = request.postDataJSON(); calls.created.push(payload)
      if (calls.fail) return route.fulfill({ status: 409, json: { success: false, message: 'Mốc giá trị gói đã tồn tại' } })
      data = { ...offer, ...payload }; offers = [data]
    } else if (path === '/api/owner/long-term-discounts/61' && request.method() === 'PATCH') {
      const payload = request.postDataJSON(); calls.created.push(payload); data = { ...offer, ...payload.settings, active: payload.active, version: 1 }; offers = [data]
    } else if (path === '/api/booking-packages/preview' && request.method() === 'POST') {
      const body = request.postDataJSON(), auto = amount >= offer.minPackageAmount ? offer.discountAmount : 0
      const discount = Math.max(auto, body.voucherCode === 'BETTER' ? 500000 : 0), points = body.pointsToUse || 0
      data = { locationId: 1, locationName: 'Sân kiểm thử', totalSessions: 2, conflictSessions: 0, listAmount: amount, voucherDiscount: discount,
        longTermDiscount: auto ? offer : null, discountSource: discount ? discount === auto ? 'LONG_TERM' : 'VOUCHER' : null,
        pointsUsed: points, pointRedemptionValue: 500, pointDiscount: points * 500, finalAmount: amount - discount - points * 500,
        sessions: body.sessions.map(session => ({ ...session, courtName: 'Sân A', startTime: '10:00', endTime: '11:00', listAmount: amount / 2, conflict: null })) }
    } else if (path === '/api/booking-packages' && request.method() === 'POST') {
      calls.submitted.push(request.postDataJSON()); data = { id: 91 }
    } else if (path === '/api/vouchers/check' && request.method() === 'POST') {
      const body = request.postDataJSON(), discount = body.selection.code === 'BETTER' ? 500000 : 50000
      data = { voucherId: body.selection.code === 'BETTER' ? 2 : 1, discountAmount: discount, orderAmount: body.orderAmount, amountAfterVoucher: body.orderAmount - discount }
    } else if (request.method() !== 'GET') return route.fulfill({ status: 400, json: { success: false, message: 'Unexpected mutation' } })
    else if (path === '/api/owner/locations') data = [{ id: 1, name: 'Sân kiểm thử', status: 'ACTIVE', pointEarningRate: 10000 }]
    else if (path === '/api/owner/long-term-discounts') data = offers
    else if (path === '/api/locations/1/vouchers') data = { content: [voucher(1, 'SMALL', 50000), voucher(2, 'BETTER', 500000)], totalPages: 1 }
    else if (path === '/api/me/loyalty-balances') data = { content: [{ id: 1, locationId: 1, pointBalance: 10000, totalPaid: 0 }], totalPages: 1 }
    else if (path === '/api/me/vouchers' || path === '/api/owner/vouchers') data = { content: [], totalPages: 0 }
    else if (path.includes('notifications')) data = path.endsWith('unread-count') ? 0 : { content: [], totalPages: 0 }
    else if (path.includes('/realtime/')) return route.fulfill({ contentType: 'text/event-stream', body: '\n' })
    return route.fulfill({ json: { success: true, data } })
  })
  await page.goto(owner ? '/owner/workspace?tab=rewards' : '/booking/package-summary')
  return calls
}

for (const width of [1366, 360, 320]) test.describe(`Giảm trực tiếp gói ${width}px`, () => {
  test.use({ viewport: { width, height: 900 } })
  test('Owner cấu hình mốc, không có ngày hết hạn và ngừng áp dụng được', async ({ page }) => {
    const calls = await setup(page, { owner: true })
    const section = page.getByRole('region', { name: 'Ưu đãi giảm trực tiếp cho gói dài hạn' })
    await section.getByText('Thêm mốc giảm trực tiếp', { exact: true }).click()
    await section.getByLabel('Tên ưu đãi', { exact: true }).fill(offer.name)
    await section.getByLabel('Giá trị gói tối thiểu (đồng)', { exact: true }).fill('5000000')
    await section.getByLabel(/^Tiền giảm trực tiếp/).fill('200000')
    await expect(section.locator('input[type=date]')).toHaveCount(0)
    await section.getByRole('button', { name: 'Thêm mốc giảm', exact: true }).click()
    await expect(section.getByText('Đã lưu ưu đãi giảm trực tiếp.', { exact: true })).toBeVisible()
    expect(calls.created[0]).toEqual({ name: offer.name, minPackageAmount: 5000000, discountAmount: 200000 })
    const current = section.locator('details').filter({ has: page.locator('summary').filter({ hasText: offer.name }) })
    await current.locator('summary').click()
    await chooseSelect(page, 'Trạng thái ưu đãi', 'false', current)
    await current.getByRole('button', { name: 'Lưu mốc giảm', exact: true }).click()
    await expect.poll(() => calls.created.length).toBe(2)
    expect(calls.created[1].active).toBe(false); expect(calls.created[1].version).toBe(0)
  })
  test('lỗi gửi giữ nguyên mốc và số tiền đã nhập', async ({ page }) => {
    const calls = await setup(page, { owner: true }); calls.fail = true
    const section = page.getByRole('region', { name: 'Ưu đãi giảm trực tiếp cho gói dài hạn' })
    await section.getByText('Thêm mốc giảm trực tiếp', { exact: true }).click()
    await section.getByLabel('Tên ưu đãi', { exact: true }).fill(offer.name)
    await section.getByLabel('Giá trị gói tối thiểu (đồng)', { exact: true }).fill('5000000')
    await section.getByLabel(/^Tiền giảm trực tiếp/).fill('200000')
    await section.getByRole('button', { name: 'Thêm mốc giảm', exact: true }).click()
    await expect(section.getByText('Mốc giá trị gói đã tồn tại', { exact: true })).toBeVisible()
    await expect(section.getByLabel(/^Tiền giảm trực tiếp/)).toHaveValue('200000')
  })
  test('gói đủ mốc tự giảm ngay và dùng điểm theo số tiền sau giảm', async ({ page }) => {
    const calls = await setup(page)
    await expect(page.getByText('Giảm ưu đãi dài hạn', { exact: true })).toBeVisible()
    const points = page.getByLabel('Số điểm muốn dùng', { exact: true })
    await expect(points).toHaveAttribute('max', '4800')
    await points.fill('4801')
    await expect(page.getByText(/Bạn được dùng tối đa 4800 điểm/)).toBeVisible()
    await points.fill('0')
    const picker = page.locator('select[data-field-label="Voucher của sân"]')
    await expect(picker).toContainText('BETTER'); await expect(picker).not.toContainText('SMALL')
    await page.screenshot({ path: test.info().outputPath('automatic-discount.png') })
    await page.getByRole('button', { name: 'Xác nhận lịch', exact: true }).filter({ visible: true }).click()
    await expect.poll(() => calls.submitted.length).toBe(1)
    expect(calls.submitted[0].voucherCode ?? null).toBeNull()
  })
  test('voucher cao hơn thay thế, bỏ voucher thì trở về giảm tự động', async ({ page }) => {
    await setup(page)
    await chooseSelect(page, 'Voucher của sân', 'code-2')
    await expect(page.getByText('Giảm voucher', { exact: true })).toBeVisible()
    await expect(page.getByLabel('Số điểm muốn dùng', { exact: true })).toHaveAttribute('max', '4500')
    await page.getByRole('button', { name: 'Bỏ voucher', exact: true }).click()
    await expect(page.getByText('Giảm ưu đãi dài hạn', { exact: true })).toBeVisible()
    await expect(page.getByLabel('Số điểm muốn dùng', { exact: true })).toHaveAttribute('max', '4800')
  })
  test('gói chưa đủ mốc không có giảm dài hạn', async ({ page }) => {
    await setup(page, { amount: 4999999 })
    await expect(page.getByText('Giảm voucher', { exact: true })).toBeVisible()
    await expect(page.getByText('Giảm ưu đãi dài hạn', { exact: true })).toHaveCount(0)
    await expect(page.locator('select[data-field-label="Voucher của sân"]')).toContainText('SMALL')
  })
})
