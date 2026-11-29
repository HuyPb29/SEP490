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
const dateAt = offset => {
  const date = new Date(today + 'T12:00:00+07:00')
  date.setDate(date.getDate() + offset)
  return new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Ho_Chi_Minh' }).format(date)
}
const time = minute => `${String(Math.floor(minute / 60)).padStart(2, '0')}:${String(minute % 60).padStart(2, '0')}`
const statuses = { '12:00': 'CLOSED', '17:30': 'BOOKED', '18:00': 'MAINTENANCE', '18:30': 'HOLDING' }
const times = ['10:00', '10:30', '11:00', '11:30', '12:00', '17:00', '17:30', '18:00', '18:30']

async function setup(page, { conflict = false, restore = false } = {}) {
  const calls = { previews: [], writes: [], failPreview: false }
  await page.addInitScript(({ today, restore }) => {
    localStorage.setItem('bms_access_token', 'package-slot-fixture')
    localStorage.setItem('bms_user_info', JSON.stringify({ user_id: 1, role_code: 'player', full_name: 'Người chơi kiểm thử' }))
    if (restore) sessionStorage.setItem('pending_package_selection', JSON.stringify({
      savedOn: today, facilityId: 1, facilityName: 'Sân kiểm thử', request: { packageType: 'RECURRING' },
      schedule: { mode: 'recurring', courtId: 111, courtTouched: true, fromDate: today, months: 1,
        selectedWeekdays: [1], perDayTimes: false, weeklyTimes: { all: { start: 600, end: 660, duration: 60 } } },
    }))
  }, { today, restore })
  await page.route('**/*', async route => {
    const request = route.request(), url = new URL(request.url())
    if (!url.hostname.match(/^(127\.0\.0\.1|localhost)$/)) return route.abort()
    if (!url.pathname.startsWith('/api/')) return route.continue()
    let data = []
    if (url.pathname === '/api/booking-packages/preview' && request.method() === 'POST') {
      const body = request.postDataJSON()
      calls.previews.push(body)
      if (calls.failPreview) return route.fulfill({ status: 503, json: { success: false, message: 'Không tải được lịch gói kiểm thử.' } })
      let sessions = body.sessions
      if (!sessions) {
        sessions = []
        for (let date = body.startDate; date <= body.endDate; ) {
          const weekday = new Date(date + 'T12:00:00').getDay() || 7
          for (const weekly of body.weeklySlots.filter(slot => slot.dayOfWeek === weekday)) sessions.push({ date, courtId: body.courtId, startMinute: weekly.startMinute, endMinute: weekly.endMinute })
          const next = new Date(date + 'T12:00:00'); next.setDate(next.getDate() + 1)
          date = `${next.getFullYear()}-${String(next.getMonth() + 1).padStart(2, '0')}-${String(next.getDate()).padStart(2, '0')}`
        }
      }
      sessions = sessions.map((session, index) => ({ ...session, courtName: session.courtId === 111 ? 'Sân A' : 'Sân B',
        startTime: time(session.startMinute), endTime: time(session.endMinute), listAmount: (session.endMinute - session.startMinute) / 30 * 60000,
        conflict: conflict && index === 0 && session.startMinute === 600 ? 'TAKEN' : null }))
      data = { locationId: 1, locationName: 'Sân kiểm thử', sessions, totalSessions: sessions.length,
        conflictSessions: sessions.filter(session => session.conflict).length,
        listAmount: sessions.reduce((sum, session) => sum + session.listAmount, 0), summary: 'Lịch gói kiểm thử' }
    } else if (request.method() !== 'GET') {
      calls.writes.push(url.pathname)
      return route.fulfill({ status: 400, json: { success: false, message: 'Không tạo đơn trong kiểm thử chọn slot.' } })
    } else if (url.pathname === '/api/locations/1/courts') data = [{ id: 111, name: 'Sân A' }, { id: 112, name: 'Sân B' }]
    else if (url.pathname === '/api/locations/1/schedules') {
      expect(url.searchParams.get('forPackage')).toBe('true')
      data = { date: url.searchParams.get('date'), maxDate: dateAt(180), courts: [111, 112].map(courtId => ({
        courtId, name: courtId === 111 ? 'Sân A' : 'Sân B', slots: times.map(time => ({ time, status: statuses[time] || 'AVAILABLE', price: 60000 })),
      })) }
    } else if (url.pathname.includes('notifications')) data = url.pathname.endsWith('unread-count') ? 0 : { content: [], totalPages: 0 }
    else if (url.pathname.includes('/realtime/')) return route.fulfill({ contentType: 'text/event-stream', body: '\n' })
    return route.fulfill({ json: { success: true, data } })
  })
  await page.goto('/facilities/1/package-booking')
  await expect(page.getByLabel('Sân', { exact: true })).toContainText('Sân A')
  return calls
}

const recurring = page => page.getByRole('region', { name: 'Khung giờ chơi hằng tuần', exact: true })
const startSlot = (page, time) => recurring(page).getByRole('button', { name: new RegExp(`^${time},`) })
const customGrid = page => page.getByRole('region', { name: 'Bảng khung giờ của ngày đang chọn', exact: true })
const customSlot = (scope, court, time) => scope.getByRole('button', { name: new RegExp(`^${court}, ${time} đến`) }).filter({ visible: true })

async function expectTone(slot, selected) {
  await expect(slot).toBeVisible()
  await expect(slot).toHaveAttribute('aria-pressed', String(selected))
  await expect.poll(() => slot.evaluate((element, selected) => {
    const probe = document.createElement('span')
    probe.style.backgroundColor = `var(--slot-${selected ? 'selected' : 'free'}-bg)`
    probe.style.color = `var(--slot-${selected ? 'selected' : 'free'}-text)`
    element.append(probe)
    const actual = getComputedStyle(element), expected = getComputedStyle(probe)
    const matches = actual.backgroundColor === expected.backgroundColor && actual.color === expected.color
    probe.remove()
    return matches
  }, selected)).toBe(true)
}

for (const width of [1366, 360, 320]) test.describe(`Chọn slot gói ${width}px`, () => {
  test.use({ viewport: { width, height: 900 } })

  test('phân biệt ô trống, ô đã chọn và hover; chọn bằng bàn phím', async ({ page }) => {
    const calls = await setup(page)
    await page.getByRole('group', { name: 'Thứ trong tuần', exact: true }).getByRole('button', { name: 'T2', exact: true }).click()
    const first = startSlot(page, '10:00'), second = startSlot(page, '10:30')
    await expectTone(first, false)
    await first.hover(); await expectTone(first, false)
    await first.click(); await expectTone(first, true)
    await page.mouse.move(1, 1); await expectTone(first, true)
    await expectTone(second, false)
    await second.focus(); await page.keyboard.press('Space')
    await expectTone(first, false); await expectTone(second, true)
    await expect(second).toContainText('✓')
    await expect(startSlot(page, '12:00')).toBeDisabled()
    await page.screenshot({ path: test.info().outputPath('recurring-slots.png') })
    expect(calls.writes).toEqual([])
  })

  test('thời lượng tô đủ ô 30 phút, đổi giờ và rút ngắn cập nhật đúng', async ({ page }) => {
    await setup(page)
    await page.getByRole('group', { name: 'Thứ trong tuần', exact: true }).getByRole('button', { name: 'T2', exact: true }).click()
    await startSlot(page, '10:00').click()
    await chooseSelect(page, 'Thời lượng mỗi buổi', '60')
    await expectTone(startSlot(page, '10:00'), true); await expectTone(startSlot(page, '10:30'), true)
    await expectTone(startSlot(page, '11:00'), false)
    await startSlot(page, '11:00').click()
    await expectTone(startSlot(page, '10:00'), false); await expectTone(startSlot(page, '10:30'), false)
    await expectTone(startSlot(page, '11:00'), true); await expectTone(startSlot(page, '11:30'), true)
    await chooseSelect(page, 'Thời lượng mỗi buổi', '30')
    await expectTone(startSlot(page, '11:00'), true); await expectTone(startSlot(page, '11:30'), false)
  })

  test('mỗi thứ một giờ giữ đúng lựa chọn khi đổi tab', async ({ page }) => {
    await setup(page)
    const days = page.getByRole('group', { name: 'Thứ trong tuần', exact: true })
    await days.getByRole('button', { name: 'T2', exact: true }).click()
    await days.getByRole('button', { name: 'T4', exact: true }).click()
    await startSlot(page, '10:00').click()
    await page.getByRole('button', { name: 'Mỗi thứ chơi một giờ khác nhau?' }).click()
    await page.getByRole('tab', { name: /^T4/ }).click()
    await startSlot(page, '11:00').click()
    await expectTone(startSlot(page, '10:00'), false); await expectTone(startSlot(page, '11:00'), true)
    await page.getByRole('tab', { name: /^T2/ }).click()
    await expectTone(startSlot(page, '10:00'), true); await expectTone(startSlot(page, '11:00'), false)
  })

  test('tự chọn: tô màu, bỏ chọn, bỏ cả dải và khóa ô không trống', async ({ page }) => {
    const calls = await setup(page)
    await page.getByRole('tab', { name: 'Tự chọn', exact: true }).click()
    await page.locator('input[data-field-label="Chọn ngày xem bảng khung giờ"]').fill(dateAt(1), { force: true })
    const grid = customGrid(page), first = customSlot(grid, 'Sân A', '10:00'), second = customSlot(grid, 'Sân A', '10:30')
    await first.click(); await expectTone(first, true); await expectTone(second, false)
    await second.click(); await expectTone(second, true)
    await first.click(); await expectTone(first, false); await expectTone(second, true)
    for (const time of ['12:00', '17:30', '18:00', '18:30']) await expect(customSlot(grid, 'Sân A', time)).toBeDisabled()
    await page.getByText('Xem chi tiết các khung giờ đã chọn', { exact: true }).click()
    await page.getByRole('list', { name: 'Các khung giờ đã chọn', exact: true }).getByRole('button', { name: /^Bỏ / }).click()
    await expectTone(second, false)
    expect(calls.writes).toEqual([])
  })

  test('tự chọn giữ màu theo ngày, sân và khi xem trước lỗi', async ({ page }) => {
    const calls = await setup(page)
    await page.getByRole('tab', { name: 'Tự chọn', exact: true }).click()
    const date = page.locator('input[data-field-label="Chọn ngày xem bảng khung giờ"]'), grid = customGrid(page)
    await date.fill(dateAt(1), { force: true }); await customSlot(grid, 'Sân A', '10:00').click()
    await date.fill(dateAt(2), { force: true }); await expectTone(customSlot(grid, 'Sân A', '10:00'), false)
    calls.failPreview = true
    await customSlot(grid, 'Sân A', '11:00').click()
    await expect(page.getByText('Không tải được lịch gói kiểm thử.', { exact: true })).toBeVisible()
    await expectTone(customSlot(grid, 'Sân A', '11:00'), true)
    if (width < 640) {
      await grid.getByRole('group', { name: 'Chọn sân xem lịch' }).getByRole('button', { name: 'Sân B', exact: true }).click()
    }
    await expectTone(customSlot(grid, 'Sân B', '11:00'), false)
    if (width < 640) await grid.getByRole('group', { name: 'Chọn sân xem lịch' }).getByRole('button', { name: /^Sân A/ }).click()
    await date.fill(dateAt(1), { force: true })
    await expectTone(customSlot(grid, 'Sân A', '10:00'), true); await expectTone(customSlot(grid, 'Sân A', '11:00'), false)
    expect(calls.writes).toEqual([])
  })

  test('slot bù tô đủ thời lượng, phân biệt buổi trùng và ô trống', async ({ page }) => {
    await setup(page, { conflict: true })
    await page.getByRole('group', { name: 'Thứ trong tuần', exact: true }).getByRole('button', { name: 'T2', exact: true }).click()
    await startSlot(page, '10:00').click()
    await chooseSelect(page, 'Thời lượng mỗi buổi', '60')
    await page.getByRole('button', { name: 'Rà soát lịch', exact: true }).click()
    await page.getByRole('region', { name: 'Lịch dự kiến các buổi đặt', exact: true }).getByRole('button', { name: 'Chọn khung giờ bù', exact: true }).click()
    const dialog = page.getByRole('dialog'), first = customSlot(dialog, 'Sân A', '11:00')
    await expect(customSlot(dialog, 'Sân A', '10:00')).toBeDisabled()
    await first.click()
    await expectTone(first, true); await expectTone(customSlot(dialog, 'Sân A', '11:30'), true)
    await expectTone(customSlot(dialog, 'Sân A', '17:00'), false)
    await page.screenshot({ path: test.info().outputPath('compensation-slots.png') })
  })

  test('khôi phục bản nháp vẫn tô đúng các ô đã chọn', async ({ page }) => {
    await setup(page, { restore: true })
    await expectTone(startSlot(page, '10:00'), true); await expectTone(startSlot(page, '10:30'), true)
    await expectTone(startSlot(page, '11:00'), false)
  })
})
