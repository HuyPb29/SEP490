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
const welcome = { id: 41, locationId: 1, name: 'Chào người mới kiểm thử', code: 'WELCOME', source: 'CAMPAIGN', targetGroup: 'NEW_PLAYERS',
  discountType: 'AMOUNT', discountValue: 10000, minOrderAmount: 0, validFrom: null, validTo: null, maxUsesPerPlayer: 1, maxTotalUses: null, budget: null, status: 'PUBLISHED', version: 0 }

async function setup(page, { owner = true, eligible = true, initial = [] } = {}) {
  const calls = { writes: [], updates: [], fail: false }
  let items = initial
  await page.addInitScript(({ owner, today, first, last }) => {
    localStorage.setItem('bms_access_token', 'welcome-fixture')
    localStorage.setItem('bms_user_info', JSON.stringify({ user_id: 1, role_code: owner ? 'owner' : 'player', full_name: 'Kiểm thử người mới', phone_number: '0901234567' }))
    sessionStorage.setItem('bms_selected_location', '1')
    sessionStorage.setItem('pending_package_selection', JSON.stringify({ facilityId: 1, facilityName: 'Sân kiểm thử', savedOn: today,
      request: { courtId: 111, packageType: 'CUSTOM', sessions: [first, last].map(date => ({ date, courtId: 111, startMinute: 600, endMinute: 660 })) } }))
  }, { owner, today, first: future(2), last: future(3) })
  await page.route('**/*', async route => {
    const request = route.request(), url = new URL(request.url()), path = url.pathname
    if (!/^(127\.0\.0\.1|localhost)$/.test(url.hostname)) return route.abort()
    if (!path.startsWith('/api/')) return route.continue()
    let data = []
    if (path === '/api/owner/vouchers' && request.method() === 'POST') {
      const body = request.postDataJSON(); calls.writes.push(body)
      if (calls.fail) return route.fulfill({ status: 503, json: { success: false, message: 'Không lưu được ưu đãi người mới kiểm thử.' } })
      data = { ...welcome, ...body, status: 'DRAFT' }; items = [data]
    } else if (path === '/api/owner/vouchers/41' && request.method() === 'PATCH') {
      const body = request.postDataJSON(); calls.updates.push(body)
      if (calls.fail) return route.fulfill({ status: 409, json: { success: false, message: 'Voucher đã thay đổi; tải lại dữ liệu' } })
      data = { ...items[0], ...body.voucher, version: items[0].version + 1 }; items = [data]
    } else if (path === '/api/owner/vouchers/41/stop' && request.method() === 'POST') {items = [{ ...items[0], status: 'STOPPED' }]; data = items[0]}
    else if (path === '/api/owner/vouchers/41/publish' && request.method() === 'POST') {items = [{ ...items[0], status: 'PUBLISHED' }]; data = items[0]}
    else if (path === '/api/vouchers/check' && request.method() === 'POST') {
      if (!eligible) return route.fulfill({ status: 400, json: { success: false, message: 'Voucher chỉ dành cho Player mới tại địa điểm' } })
      data = { voucherId: 41, orderAmount: 100000, discountAmount: 10000, amountAfterVoucher: 90000 }
    } else if (path === '/api/booking-packages/preview' && request.method() === 'POST') {
      const body = request.postDataJSON(), discount = body.voucherCode ? 10000 : 0
      data = { locationId: 1, locationName: 'Sân kiểm thử', totalSessions: 2, conflictSessions: 0, listAmount: 100000, voucherDiscount: discount,
        finalAmount: 100000 - discount, pointDiscount: 0, pointsUsed: 0, sessions: body.sessions.map(session => ({ ...session, courtName: 'Sân A', startTime: '10:00', endTime: '11:00', listAmount: 50000, conflict: null })) }
    } else if (request.method() !== 'GET') return route.fulfill({ status: 400, json: { success: false, message: 'Unexpected mutation' } })
    else if (path === '/api/owner/locations') data = [{ id: 1, name: 'Sân kiểm thử', status: 'ACTIVE' }]
    else if (path === '/api/owner/vouchers') data = { content: items, totalPages: 1 }
    else if (path === '/api/locations/1/vouchers') data = { content: [welcome], totalPages: 1 }
    else if (path === '/api/me/vouchers' || path === '/api/me/loyalty-balances') data = { content: [], totalPages: 0 }
    else if (path.includes('notifications')) data = path.endsWith('unread-count') ? 0 : { content: [], totalPages: 0 }
    else if (path.includes('/realtime/')) return route.fulfill({ contentType: 'text/event-stream', body: '\n' })
    return route.fulfill({ json: { success: true, data } })
  })
  await page.goto(owner ? '/owner/workspace?tab=rewards' : '/booking/package-summary')
  return calls
}

async function fillWelcome(page) {
  await page.getByRole('button', { name: 'Tạo ưu đãi người mới', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: 'Tạo ưu đãi người mới', exact: true })
  await dialog.getByLabel('Tên phiếu ưu đãi', { exact: true }).fill(welcome.name)
  await dialog.getByLabel('Mức giảm (đồng)', { exact: true }).fill('10000')
  await dialog.getByLabel(/^Mã phiếu ưu đãi/).fill('WELCOME')
  return dialog
}

for (const width of [1366, 360, 320]) test.describe(`Ưu đãi người mới ${width}px`, () => {
  test.use({ viewport: { width, height: 900 } })
  test('Owner cấu hình riêng, luôn mở và cố định một lượt', async ({ page }) => {
    const calls = await setup(page), dialog = await fillWelcome(page)
    await expect(dialog.locator('input[type=date]')).toHaveCount(0)
    await expect(dialog.locator('[name=budget], [name=maxUsesPerPlayer], [name=maxTotalUses]')).toHaveCount(0)
    await expect(dialog.getByRole('complementary', { name: 'Xem trước phiếu ưu đãi' })).toContainText('Luôn áp dụng · 1 lần/người tại địa điểm')
    await dialog.getByRole('button', { name: 'Tạo và phát hành', exact: true }).click()
    await expect(dialog).toHaveCount(0)
    expect(calls.writes[0]).toMatchObject({ targetGroup: 'NEW_PLAYERS', maxUsesPerPlayer: 1, budget: null, maxTotalUses: null, validFrom: null, validTo: null, grantValidDays: null })
    await expect(page.getByRole('region', { name: 'Ưu đãi người mới', exact: true })).toContainText(welcome.name)
    await expect(page.getByRole('region', { name: 'Voucher sự kiện/ngày lễ', exact: true })).not.toContainText(welcome.name)
  })
  test('giảm phần trăm vẫn bắt buộc có trần và lưu lỗi giữ nội dung', async ({ page }) => {
    const calls = await setup(page), dialog = await fillWelcome(page)
    await chooseSelect(page, 'Kiểu giảm', 'PERCENT', dialog)
    await dialog.getByLabel('Mức giảm (1–99%)', { exact: true }).fill('10')
    await dialog.getByRole('button', { name: 'Tạo và phát hành', exact: true }).click()
    expect(calls.writes).toHaveLength(0)
    await dialog.getByLabel(/^Giảm tối đa mỗi đơn/).fill('20000')
    calls.fail = true
    await dialog.getByRole('button', { name: 'Tạo và phát hành', exact: true }).click()
    await expect(dialog.getByText('Không lưu được ưu đãi người mới kiểm thử.', { exact: true })).toBeVisible()
    await expect(dialog.getByLabel(/^Giảm tối đa mỗi đơn/)).toHaveValue('20000')
    await expect(dialog.getByLabel('Tên phiếu ưu đãi', { exact: true })).toHaveValue(welcome.name)
  })
  test('đã có voucher thì chỉ sửa cùng ID/version, không tạo thêm hoặc mất lịch sử', async ({ page }) => {
    const calls = await setup(page, { initial: [{ ...welcome, usedCount: 7, budgetUsed: 70000, version: 4 }] })
    const region = page.getByRole('region', { name: 'Ưu đãi người mới', exact: true })
    await expect(region.getByRole('button', { name: 'Tạo ưu đãi người mới', exact: true })).toHaveCount(0)
    await expect(region).toContainText('Mỗi địa điểm chỉ có một voucher')
    await expect(region).toContainText('Không xét ngày tạo tài khoản')
    const card = region.locator('details')
    await card.locator('summary').click()
    await card.getByLabel('Tên phiếu ưu đãi', { exact: true }).fill('Người mới đổi mức giảm')
    await card.getByLabel('Mức giảm (đồng)', { exact: true }).fill('15000')
    await card.getByRole('button', { name: 'Lưu voucher', exact: true }).click()
    await expect(card.locator('summary')).toContainText('Người mới đổi mức giảm')
    await expect(card.locator('summary')).toContainText('Đã dùng 7 lượt')
    expect(calls.writes).toHaveLength(0)
    expect(calls.updates[0]).toMatchObject({ version: 4, voucher: { discountValue: 15000, targetGroup: 'NEW_PLAYERS' } })
    await expect(region.locator('details')).toHaveCount(1)
  })
  test('ưu đãi đã dừng vẫn sửa và áp dụng lại trên cùng voucher', async ({ page }) => {
    const calls = await setup(page, { initial: [{ ...welcome, status: 'STOPPED', version: 3 }] })
    const region = page.getByRole('region', { name: 'Ưu đãi người mới', exact: true })
    await expect(region.getByRole('button', { name: 'Tạo ưu đãi người mới', exact: true })).toHaveCount(0)
    const card = region.locator('details'); await card.locator('summary').click()
    await expect(card.getByRole('button', { name: 'Lưu voucher', exact: true })).toBeVisible()
    await card.getByRole('button', { name: 'Áp dụng lại ưu đãi người mới', exact: true }).click()
    await expect(card.locator('summary')).toContainText('Đã phát hành')
    expect(calls.writes).toHaveLength(0)
  })
  test('Player mới có nhóm riêng và áp dụng được ưu đãi', async ({ page }) => {
    await setup(page, { owner: false })
    const picker = page.getByLabel('Ưu đãi người mới', { exact: true })
    await expect(page.locator('select[data-field-label="Ưu đãi người mới"]')).toContainText('người mới tại địa điểm, chỉ 1 lần')
    await expect(page.getByLabel('Voucher của sân', { exact: true })).toHaveCount(0)
    await chooseSelect(page, 'Ưu đãi người mới', 'code-41')
    await expect(page.getByText(/Đã áp dụng Chào người mới kiểm thử, giảm 10\.000đ/)).toBeVisible()
    await expect(page.getByRole('complementary', { name: 'Chi phí và xác nhận gói' }).getByText('90.000đ', { exact: true })).toBeVisible()
    await picker.scrollIntoViewIfNeeded()
    await page.screenshot({ path: test.info().outputPath('welcome-checkout.png') })
  })
  test('Player đã có thanh toán không được chọn ưu đãi người mới', async ({ page }) => {
    await setup(page, { owner: false, eligible: false })
    await expect(page.getByText('Chưa có voucher phù hợp. Bạn có thể tiếp tục không dùng voucher.', { exact: true })).toBeVisible()
    await expect(page.getByLabel('Ưu đãi người mới', { exact: true })).toHaveCount(0)
  })
})
