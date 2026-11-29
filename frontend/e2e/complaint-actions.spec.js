import { test, expect } from '@playwright/test'

async function setup(page, { mode = 'late', eligible = true, paymentId = 9001 } = {}) {
  const playDate = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Ho_Chi_Minh' }).format(new Date(Date.now() + 86400000))
  const booking = { id: 7001, bookingCode: 'COMPLAINT-7001', locationId: 1, locationName: 'Cầu lông kiểm thử', courtId: 111, courtName: 'Sân A',
    playDate, startTime: '17:00', endTime: '18:00', finalAmount: 90000, listAmount: 90000, voucherDiscount: 0, pointDiscount: 0,
    status: mode === 'late' ? 'AWAITING_CONFIRMATION' : mode === 'rejected' ? 'PAYMENT_REJECTED' : 'CONFIRMED', paymentId,
    reschedule: { canReschedule: false }, createdAt: new Date().toISOString() }
  const packageBooking = { ...booking, id: 31, status: 'CANCELLED_BY_FACILITY', packageType: 'CUSTOM', startDate: playDate, endDate: playDate, sessions: [booking], sessionCount: 1 }
  let writes = 0
  await page.addInitScript(() => {
    localStorage.setItem('bms_access_token', 'complaint-fixture')
    localStorage.setItem('bms_user_info', JSON.stringify({ user_id: 1, role_code: 'player', full_name: 'Người chơi kiểm thử' }))
  })
  await page.route('**/*', async route => {
    const request = route.request(), url = new URL(request.url())
    if (url.origin !== new URL(page.url() === 'about:blank' ? request.url() : page.url()).origin) return route.abort()
    if (!url.pathname.startsWith('/api/')) return route.continue()
    if (request.method() !== 'GET') { writes++; return route.fulfill({ status: 400, json: { success: false, message: 'No mutations during complaint navigation checks' } }) }
    let data = []
    if (url.pathname === '/api/bookings/7001') data = booking
    if (url.pathname === '/api/booking-packages/31') data = packageBooking
    if (url.pathname === '/api/payments/9001') data = { id: 9001, status: mode === 'rejected' ? 'REJECTED' : 'AWAITING_CONFIRMATION', submittedAt: new Date(Date.now() - 16 * 60000).toISOString() }
    if (url.pathname === '/api/complaints/late-payment-eligibility') {
      expect(url.searchParams.get('bookingId')).toBe('7001')
      if (eligible === 'error') return route.fulfill({ status: 503, json: { success: false, message: 'Eligibility unavailable' } })
      data = eligible
    }
    if (url.pathname === '/api/me/bookings') data = { content: mode === 'history-single' ? [booking] : [], totalPages: 1 }
    if (url.pathname === '/api/me/booking-packages') data = { content: mode === 'history-package' ? [packageBooking] : [], totalPages: 1 }
    if (url.pathname === '/api/me/complaints') data = { content: [], totalPages: 0 }
    if (url.pathname.includes('notifications')) data = url.pathname.endsWith('unread-count') ? 0 : { content: [], totalPages: 0, unreadCount: 0 }
    if (url.pathname.includes('/realtime/')) return route.fulfill({ contentType: 'text/event-stream', body: '\n' })
    return route.fulfill({ json: { success: true, data, timestamp: new Date().toISOString() } })
  })
  await page.goto(mode.startsWith('history') ? '/my-bookings?' + (mode === 'history-package' ? 'packageId=31' : 'bookingId=7001') : '/booking/payment?bookingId=7001')
  return () => writes
}

async function expectClearAction(page, action) {
  await expect(action).toBeVisible()
  await action.evaluate(element => element.scrollIntoView({ block: 'center', inline: 'nearest' }))
  const metrics = await action.evaluate(element => {
    const rect = element.getBoundingClientRect(), style = getComputedStyle(element)
    const hit = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2)
    let clipped = false
    for (let parent = element.parentElement; parent && parent !== document.body; parent = parent.parentElement) {
      const ps = getComputedStyle(parent), pr = parent.getBoundingClientRect()
      if (['hidden', 'auto', 'scroll', 'clip'].includes(ps.overflowY) && (rect.top < pr.top - 1 || rect.bottom > pr.bottom + 1)) clipped = true
      if (['hidden', 'auto', 'scroll', 'clip'].includes(ps.overflowX) && (rect.left < pr.left - 1 || rect.right > pr.right + 1)) clipped = true
    }
    return { height: rect.height, border: parseFloat(style.borderTopWidth), background: style.backgroundColor, clipped,
      inside: rect.left >= 0 && rect.right <= innerWidth + 1 && rect.top >= 0 && rect.bottom <= innerHeight + 1,
      receivesClick: hit === element || element.contains(hit) }
  })
  expect(metrics.height).toBeGreaterThanOrEqual(44)
  expect(metrics.border).toBeGreaterThan(0)
  expect(metrics.background).not.toBe('rgba(0, 0, 0, 0)')
  expect(metrics.clipped).toBe(false)
  expect(metrics.inside).toBe(true)
  expect(metrics.receivesClick).toBe(true)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true)
  await page.screenshot({ path: test.info().outputPath('complaint-action.png') })
}

for (const width of [1366, 360, 320]) {
  test.describe(`Khiếu nại ${width}px`, () => {
    test.use({ viewport: { width, height: 900 } })
    test('thanh toán trễ có nút rõ ràng và mở đúng booking/payment', async ({ page }) => {
      const writes = await setup(page)
      const action = page.getByRole('link', { name: 'Gửi khiếu nại xác nhận thanh toán trễ', exact: true })
      await expectClearAction(page, action)
      await expect(action).toHaveAttribute('href', '/my-complaints?bookingId=7001&paymentId=9001')
      await action.focus(); await page.keyboard.press('Enter')
      await expect(page).toHaveURL(/\/my-complaints\?bookingId=7001&paymentId=9001$/)
      expect(writes()).toBe(0)
    })
    for (const eligible of [false, 'error']) test(`không hiện khiếu nại trễ khi eligibility=${eligible}`, async ({ page }) => {
      const writes = await setup(page, { eligible })
      await expect(page.getByText('Chứng từ đang chờ xác nhận', { exact: true })).toBeVisible()
      await expect(page.getByRole('link', { name: 'Gửi khiếu nại xác nhận thanh toán trễ', exact: true })).toHaveCount(0)
      expect(writes()).toBe(0)
    })
    test('thanh toán bị từ chối có nút khiếu nại đúng booking', async ({ page }) => {
      const writes = await setup(page, { mode: 'rejected' })
      const action = page.getByRole('link', { name: 'Gửi khiếu nại', exact: true })
      await expectClearAction(page, action); await action.click()
      await expect(page).toHaveURL(/\/my-complaints\?bookingId=7001$/); expect(writes()).toBe(0)
    })
    test('chi tiết booking có nút khiếu nại dễ bấm', async ({ page }) => {
      const writes = await setup(page, { mode: 'history-single' })
      const action = page.getByRole('button', { name: 'Gửi khiếu nại', exact: true })
      await expectClearAction(page, action); await action.click()
      await expect(page).toHaveURL(/\/my-complaints\?bookingId=7001$/); expect(writes()).toBe(0)
    })
    for (const paymentId of [null, 9001]) test(`gói bị sân hủy với paymentId=${paymentId} mở khiếu nại của buổi`, async ({ page }) => {
      const writes = await setup(page, { mode: 'history-package', paymentId })
      const action = page.getByRole('link', { name: 'Gửi khiếu nại', exact: true })
      await expectClearAction(page, action); await action.click()
      await expect(page).toHaveURL(/\/my-complaints\?bookingId=7001$/); expect(writes()).toBe(0)
    })
  })
}
