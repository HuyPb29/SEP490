import { test, expect } from '@playwright/test'

// Exercise the shared visible listbox; read the bridge only to identify an option label.
async function chooseSelect(page, label, value, scope = page) {
  const trigger = scope.getByRole('button', { name: new RegExp(label) })
  const bridge = trigger.locator('xpath=ancestor::*[@data-ui-control="select"][1]').locator('select')
  const optionLabel = await bridge.locator('option').evaluateAll((options, target) => options.find(option => option.value === target)?.textContent, value)
  await trigger.click()
  await page.getByRole('option', { name: optionLabel, exact: true }).click()
}


const today = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Ho_Chi_Minh' }).format(new Date())
const future = offset => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Ho_Chi_Minh' }).format(new Date(Date.now() + offset * 86400000))
const campaign = { id: 7, locationId: 1, code: 'CAP10', name: 'Ưu đãi có trần', source: 'CAMPAIGN', targetGroup: 'ALL_PLAYERS',
  discountType: 'PERCENT', discountValue: 10, maxDiscountAmount: 200000, minOrderAmount: 0, validFrom: today, validTo: future(14),
  maxUsesPerPlayer: 1, maxTotalUses: 100, usedCount: 0, budget: 1000000, budgetUsed: 0, status: 'PUBLISHED', version: 3 }

async function setup(page, { mode = 'owner', legacy = false } = {}) {
  const calls = { writes: [], failCreate: false }
  let items = legacy ? [{ ...campaign, maxDiscountAmount: null }] : []
  await page.addInitScript(({ mode, today, first, last }) => {
    localStorage.setItem('bms_access_token', 'voucher-cap-fixture')
    localStorage.setItem('bms_user_info', JSON.stringify({ user_id: 1, role_code: mode === 'owner' ? 'owner' : 'player', full_name: 'Người kiểm thử', phone_number: '0901234567' }))
    sessionStorage.setItem('bms_selected_location', '1')
    sessionStorage.setItem('pending_package_selection', JSON.stringify({ facilityId: 1, facilityName: 'Sân kiểm thử', savedOn: today,
      request: { courtId: 111, packageType: 'CUSTOM', startDate: first, endDate: last,
        sessions: [first, last].map(date => ({ date, courtId: 111, startMinute: 600, endMinute: 660 })) } }))
  }, { mode, today, first: future(1), last: future(2) })
  await page.route('**/*', async route => {
    const request = route.request(), url = new URL(request.url()), path = url.pathname
    if (!/^(127\.0\.0\.1|localhost)$/.test(url.hostname)) return route.abort()
    if (!path.startsWith('/api/')) return route.continue()
    let data = []
    if (path === '/api/owner/vouchers' && request.method() === 'POST') {
      const payload = request.postDataJSON(); calls.writes.push({ path, payload })
      if (calls.failCreate) return route.fulfill({ status: 503, json: { success: false, message: 'Không thể lưu voucher kiểm thử.' } })
      data = { ...campaign, ...payload, id: 21, status: 'DRAFT' }; items.push(data)
    } else if (path === '/api/owner/vouchers/21/publish' && request.method() === 'POST') {
      items = items.map(item => item.id === 21 ? { ...item, status: 'PUBLISHED' } : item); data = items.at(-1)
    } else if (path === '/api/owner/vouchers/7/max-discount' && request.method() === 'PATCH') {
      const payload = request.postDataJSON(); calls.writes.push({ path, payload, location: request.headers()['x-location-id'] })
      items = [{ ...items[0], maxDiscountAmount: payload.maxDiscountAmount, version: 4 }]; data = items[0]
    } else if (path === '/api/vouchers/check' && request.method() === 'POST') {
      const body = request.postDataJSON()
      data = { voucherId: 7, orderAmount: body.orderAmount, discountAmount: 200000, amountAfterVoucher: body.orderAmount - 200000 }
    } else if (path === '/api/booking-packages/preview' && request.method() === 'POST') {
      const body = request.postDataJSON(), discount = body.voucherCode ? 200000 : 0
      data = { locationId: 1, locationName: 'Sân kiểm thử', totalSessions: 2, conflictSessions: 0, listAmount: 50000000,
        voucherDiscount: discount, pointDiscount: 0, finalAmount: 50000000 - discount, pointsUsed: 0, sessions: body.sessions.map(session => ({
          ...session, startTime: '10:00', endTime: '11:00', courtName: 'Sân A', listAmount: 25000000, conflict: null,
        })) }
    } else if (request.method() !== 'GET') {
      calls.writes.push({ path }); return route.fulfill({ status: 400, json: { success: false, message: 'Unexpected mutation' } })
    } else if (path === '/api/owner/locations') data = [{ id: 1, name: 'Sân kiểm thử', status: 'ACTIVE', pointEarningRate: 10000 }]
    else if (path === '/api/owner/vouchers') data = { content: items, totalPages: 1 }
    else if (path === '/api/locations') data = [{ id: 1, name: 'Sân kiểm thử' }]
    else if (path === '/api/locations/1/vouchers') data = { content: [campaign], totalPages: 1 }
    else if (path === '/api/me/vouchers') data = { content: mode === 'wallet' ? [{ grantId: 41, grantStatus: 'AVAILABLE', grantedAt: today + 'T08:00:00', expiresAt: future(14) + 'T23:00:00', voucher: campaign }] : [], totalPages: 1 }
    else if (path.includes('notifications')) data = path.endsWith('unread-count') ? 0 : { content: [], totalPages: 0 }
    else if (path.includes('/realtime/')) return route.fulfill({ contentType: 'text/event-stream', body: '\n' })
    return route.fulfill({ json: { success: true, data } })
  })
  await page.goto(mode === 'owner' ? '/owner/workspace?tab=rewards' : mode === 'wallet' ? '/my-rewards' : '/booking/package-summary')
  return calls
}

async function fillCampaign(page, percent = true) {
  await page.getByRole('button', { name: 'Tạo voucher sự kiện', exact: true }).click()
  const dialog = page.getByRole('dialog')
  await dialog.getByLabel('Tên phiếu ưu đãi', { exact: true }).fill('Ưu đãi có trần')
  await chooseSelect(page, 'Kiểu giảm', percent ? 'PERCENT' : 'AMOUNT', dialog)
  await dialog.getByLabel(percent ? 'Mức giảm (1–99%)' : 'Mức giảm (đồng)', { exact: true }).fill(percent ? '10' : '50000')
  await dialog.locator('input[data-field-label="Đến ngày"]').fill(future(14), { force: true })
  await dialog.getByLabel(/^Mã phiếu ưu đãi/).fill('CAP10')
  await dialog.getByLabel('Lượt dùng mỗi người', { exact: true }).fill('1')
  await dialog.getByLabel(/^Tổng lượt dùng của chiến dịch/).fill('100')
  await dialog.getByLabel(/^Ngân sách \(đồng\)/).fill('1000000')
  return dialog
}

for (const width of [1366, 360, 320]) test.describe(`Voucher có trần ${width}px`, () => {
  test.use({ viewport: { width, height: 900 } })

  test('đổi kiểu giảm bằng thao tác bàn phím thực tế', async ({ page }) => {
    await setup(page)
    await page.getByRole('button', { name: 'Tạo voucher sự kiện', exact: true }).click()
    const dialog = page.getByRole('dialog'), select = dialog.getByRole('button', { name: /Kiểu giảm/ })
    await dialog.getByLabel('Tên phiếu ưu đãi', { exact: true }).fill('Christmest')
    await select.focus()
    await page.keyboard.press('Space')
    await page.keyboard.press('ArrowDown')
    await page.keyboard.press('Enter')
    await expect(dialog.locator('select[data-field-label="Kiểu giảm"]')).toHaveValue('PERCENT')
    await expect(dialog.getByLabel(/^Giảm tối đa mỗi đơn/)).toBeVisible()
    await select.press('Space')
    await page.keyboard.press('ArrowUp')
    await page.keyboard.press('Enter')
    await expect(dialog.locator('select[data-field-label="Kiểu giảm"]')).toHaveValue('AMOUNT')
    await expect(dialog.getByLabel('Tên phiếu ưu đãi', { exact: true })).toHaveValue('Christmest')
  })

  test('Owner nhập trần, xem trước và gửi đúng số tiền', async ({ page }) => {
    const calls = await setup(page), dialog = await fillCampaign(page)
    await dialog.getByLabel(/^Giảm tối đa mỗi đơn/).fill('200000')
    await expect(dialog.getByRole('complementary', { name: 'Xem trước phiếu ưu đãi' })).toContainText(/Tối đa 200[.,]000\s*₫\/đơn/)
    await page.screenshot({ path: test.info().outputPath('voucher-cap-form.png') })
    await dialog.getByRole('button', { name: 'Tạo và phát hành', exact: true }).click()
    await expect(dialog).toHaveCount(0)
    expect(calls.writes[0].payload.maxDiscountAmount).toBe(200000)
    expect(calls.writes[0].payload.discountValue).toBe(10)
    expect(calls.writes[0].payload.budget).toBe(1000000)
  })

  test('chặn trống, âm, 0, số lẻ và quá 12 chữ số trước khi gửi', async ({ page }) => {
    const calls = await setup(page), dialog = await fillCampaign(page), input = dialog.getByLabel(/^Giảm tối đa mỗi đơn/)
    for (const value of ['', '0', '-1', '1.5', '1000000000000']) {
      await input.fill(value); await dialog.getByRole('button', { name: 'Tạo và phát hành', exact: true }).click()
      await expect(input).toHaveAttribute('aria-invalid', 'true')
      expect(calls.writes).toHaveLength(0)
    }
  })

  test('đổi sang giảm tiền không gửi trần phần trăm cũ', async ({ page }) => {
    const calls = await setup(page), dialog = await fillCampaign(page)
    await dialog.getByLabel(/^Giảm tối đa mỗi đơn/).fill('200000')
    await chooseSelect(page, 'Kiểu giảm', 'AMOUNT', dialog)
    await dialog.getByLabel('Mức giảm (đồng)', { exact: true }).fill('50000')
    await expect(dialog.getByLabel(/^Giảm tối đa mỗi đơn/)).toHaveCount(0)
    await dialog.getByRole('button', { name: 'Tạo và phát hành', exact: true }).click()
    await expect(dialog).toHaveCount(0)
    expect(calls.writes[0].payload.maxDiscountAmount).toBeNull()
  })

  test('lỗi lưu giữ nguyên trần và nội dung form', async ({ page }) => {
    const calls = await setup(page), dialog = await fillCampaign(page)
    calls.failCreate = true
    await dialog.getByLabel(/^Giảm tối đa mỗi đơn/).fill('200000')
    await dialog.getByRole('button', { name: 'Tạo và phát hành', exact: true }).click()
    await expect(dialog.getByText('Không thể lưu voucher kiểm thử.', { exact: true })).toBeVisible()
    await expect(dialog.getByLabel(/^Giảm tối đa mỗi đơn/)).toHaveValue('200000')
    await expect(dialog.getByLabel('Tên phiếu ưu đãi', { exact: true })).toHaveValue('Ưu đãi có trần')
  })

  test('bổ sung trần voucher cũ đúng phiên bản và địa điểm', async ({ page }) => {
    const calls = await setup(page, { legacy: true })
    await page.locator('details').filter({ has: page.locator('summary').filter({ hasText: 'Ưu đãi có trần' }) }).locator('summary').click()
    await page.getByLabel(/^Giảm tối đa mỗi đơn/).fill('200000')
    await page.getByRole('button', { name: 'Lưu trần giảm', exact: true }).click()
    await expect(page.getByRole('button', { name: 'Lưu trần giảm', exact: true })).toHaveCount(0)
    expect(calls.writes).toEqual([{ path: '/api/owner/vouchers/7/max-discount', payload: { version: 3, maxDiscountAmount: 200000 }, location: '1' }])
  })

  test('ví Player hiển thị trần trên voucher phần trăm', async ({ page }) => {
    await setup(page, { mode: 'wallet' })
    await expect(page.getByRole('article', { name: 'Ưu đãi có trần' })).toContainText('Tối đa 200.000đ/đơn')
  })

  test('checkout hiển thị trần và nhận tiền giảm từ API', async ({ page }) => {
    const calls = await setup(page, { mode: 'checkout' })
    const picker = page.locator('select[data-field-label="Voucher của sân"]')
    await expect(picker).toContainText('tối đa 200.000đ/đơn')
    await chooseSelect(page, 'Voucher của sân', 'code-7')
    await expect(page.getByText(/Đã áp dụng Ưu đãi có trần, giảm 200\.000đ/)).toBeVisible()
    expect(calls.writes).toHaveLength(0)
  })
})
