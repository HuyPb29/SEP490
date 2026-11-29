import { test, expect } from '@playwright/test'

async function openMatchForm(page) {
  const playDate = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Ho_Chi_Minh' }).format(new Date(Date.now() + 2 * 86400000))
  const booking = { id: 7001, bookingCode: 'MATCH-7001', status: 'CONFIRMED', teamId: 21, teamName: 'Đội kiểm thử',
    locationId: 1, locationName: 'Cầu lông kiểm thử', locationAddress: 'Hà Nội', courtId: 111, courtName: 'Sân A',
    playDate, startTime: '17:00', endTime: '18:00', listAmount: 90000, finalAmount: 90000,
    voucherDiscount: 0, pointDiscount: 0, reschedule: { canReschedule: false }, createdAt: new Date().toISOString() }
  const state = { posts: [], reply: null }
  await page.addInitScript(() => {
    localStorage.setItem('bms_access_token', 'match-fixture')
    localStorage.setItem('bms_user_info', JSON.stringify({ user_id: 1, role_code: 'player', full_name: 'Đội trưởng kiểm thử' }))
  })
  await page.route('**/*', async route => {
    const request = route.request(), url = new URL(request.url())
    if (url.origin !== new URL(page.url() === 'about:blank' ? request.url() : page.url()).origin) return route.abort()
    if (!url.pathname.startsWith('/api/')) return route.continue()
    if (url.pathname === '/api/matches' && request.method() === 'POST') {
      state.posts.push(request.postDataJSON())
      if (state.reply) return state.reply(route)
      return route.fulfill({ status: 201, json: { success: true, data: { id: 8001 } } })
    }
    let data = []
    if (url.pathname === '/api/me/bookings') data = { content: [booking], totalPages: 1, totalElements: 1 }
    if (url.pathname === '/api/me/booking-packages') data = { content: [], totalPages: 0, totalElements: 0 }
    if (url.pathname === '/api/bookings/7001') data = booking
    if (url.pathname === '/api/me/teams') data = [{ id: 21, name: 'Đội kiểm thử', captain: true, skillLevel: 'Trung bình' }]
    if (url.pathname.includes('notifications')) data = url.pathname.endsWith('unread-count') ? 0 : { content: [], totalPages: 0, unreadCount: 0 }
    if (url.pathname.includes('/realtime/')) return route.fulfill({ contentType: 'text/event-stream', body: '\n' })
    return route.fulfill({ json: { success: true, data } })
  })
  await page.goto('/my-bookings?bookingId=7001')
  await page.getByRole('button', { name: 'Tạo kèo', exact: true }).click()
  return { ...state, state,
    current: page.getByRole('spinbutton', { name: 'Số người đã có (kể cả bạn)', exact: true }),
    needed: page.getByRole('spinbutton', { name: 'Số người cần thêm', exact: true }),
    consent: page.getByRole('checkbox', { name: 'Tôi đồng ý cho người chơi được duyệt vào kèo xem số điện thoại của tôi.', exact: true }),
    submit: page.getByRole('button', { name: 'Mở kèo', exact: true }) }
}

for (const width of [1366, 360]) {
  test.describe(`Mở kèo ${width}px`, () => {
    test.use({ viewport: { width, height: 900 } })

    test('xóa và gõ lại số người không tự nhảy về 7', async ({ page }) => {
      const form = await openMatchForm(page)
      await form.current.fill('')
      await expect(form.current).toHaveValue('')
      await form.current.pressSequentially('2')
      await expect(form.current).toHaveValue('2')
      await form.needed.fill('')
      await expect(form.needed).toHaveValue('')
      await form.needed.pressSequentially('4')
      await expect(form.needed).toHaveValue('4')
      expect(form.posts).toHaveLength(0)
      expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1)).toBe(true)
      await page.screenshot({ path: test.info().outputPath('match-form.png') })
    })
    test('form là popup modal, giữ focus và đóng bằng Escape về nút Tạo kèo', async ({ page }) => {
      const form = await openMatchForm(page)
      const dialog = page.getByRole('dialog', { name: 'Mở kèo tìm người chơi', exact: true })
      await expect(dialog).toBeVisible()
      expect(await dialog.evaluate(node => node.matches(':modal'))).toBe(true)
      await expect(form.current).toBeFocused()
      const close = dialog.getByRole('button', { name: 'Đóng', exact: true })
      await close.focus(); await page.keyboard.press('Tab')
      await expect(form.current).toBeFocused()
      await page.keyboard.press('Escape')
      await expect(dialog).toHaveCount(0)
      await expect(page.getByRole('button', { name: 'Tạo kèo', exact: true })).toBeFocused()
      expect(form.posts).toHaveLength(0)
    })
    test('bấm nền ngoài hoặc Đóng đều quay về chi tiết, mở lại form sạch', async ({ page }) => {
      const form = await openMatchForm(page)
      const dialog = page.getByRole('dialog', { name: 'Mở kèo tìm người chơi', exact: true })
      await form.current.fill('2')
      await page.mouse.click(3, 3)
      await expect(dialog).toHaveCount(0)
      await page.getByRole('button', { name: 'Tạo kèo', exact: true }).click()
      await expect(form.current).toHaveValue('4')
      await dialog.getByRole('button', { name: 'Đóng', exact: true }).click()
      await expect(dialog).toHaveCount(0)
      expect(form.posts).toHaveLength(0)
    })

    test('chặn trống, ngoài khoảng và số thập phân khi gửi', async ({ page }) => {
      const form = await openMatchForm(page)
      await form.consent.check()
      for (const value of ['', '0', '-1', '8', '2.5']) {
        await form.current.fill(value)
        await form.submit.click()
        await expect(page.getByRole('alert')).toContainText('Số người đã có phải là số nguyên từ 1 đến 7.')
        expect(form.posts).toHaveLength(0)
      }
      await form.current.fill('2')
      await form.needed.fill('')
      await form.submit.click()
      await expect(page.getByRole('alert')).toContainText('Số người cần thêm phải là số nguyên từ 1 đến 7.')
      expect(form.posts).toHaveLength(0)
    })

    test('giữ kiểm tra tổng tối đa 8, đồng ý chia sẻ và trình độ', async ({ page }) => {
      const form = await openMatchForm(page)
      await expect(form.submit).toBeDisabled()
      await expect(page.getByRole('button', { name: /Trình độ của kèo/ })).toContainText('Trung bình')
      await form.current.fill('7'); await form.needed.fill('2'); await form.consent.check(); await form.submit.click()
      await expect(page.getByRole('alert')).toContainText('Tổng số người tối đa là 8')
      expect(form.posts).toHaveLength(0)
    })

    for (const [current, needed] of [[1, 7], [7, 1]]) {
      test(`gửi số nguyên ${current}+${needed} ở biên tổng 8`, async ({ page }) => {
        const form = await openMatchForm(page)
        await form.current.fill(String(current)); await form.needed.fill(String(needed)); await form.consent.check(); await form.submit.click()
        await expect(page.getByText('Đã mở kèo thành công.', { exact: false })).toBeVisible()
        expect(form.posts).toEqual([{ bookingId: 7001, currentPlayers: current, neededPlayers: needed, skillLevel: 'Trung bình', phoneConsent: true }])
      })
    }

    test('lỗi API giữ dữ liệu và khóa thao tác gửi đúp', async ({ page }) => {
      const form = await openMatchForm(page)
      let release
      const gate = new Promise(resolve => { release = resolve })
      form.state.reply = async route => { await gate; return route.fulfill({ status: 503, json: { success: false, message: 'Không mở được kèo kiểm thử.' } }) }
      await form.current.fill('2'); await form.needed.fill('4'); await form.consent.check()
      await form.submit.evaluate(button => { button.click(); button.click() })
      await expect(form.current).toBeDisabled(); await expect(form.needed).toBeDisabled()
      const dialog = page.getByRole('dialog', { name: 'Mở kèo tìm người chơi', exact: true })
      await expect(dialog.getByRole('button', { name: 'Đóng', exact: true })).toBeDisabled()
      await page.keyboard.press('Escape'); await page.mouse.click(3, 3)
      await expect(dialog).toBeVisible()
      await expect.poll(() => form.posts.length).toBe(1)
      release()
      await expect(page.getByRole('alert')).toContainText('Không mở được kèo kiểm thử.')
      await expect(form.current).toHaveValue('2'); await expect(form.needed).toHaveValue('4'); await expect(form.consent).toBeChecked()
      form.state.reply = null
      await form.submit.click()
      await expect(page.getByText('Đã mở kèo thành công.', { exact: false })).toBeVisible()
      expect(form.posts).toHaveLength(2)
      expect(form.posts[1]).toMatchObject({ currentPlayers: 2, neededPlayers: 4 })
    })
  })
}
