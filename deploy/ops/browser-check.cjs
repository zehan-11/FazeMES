// Optional acceptance check using the developer's installed Playwright and local Chromium.
const assert = require('node:assert/strict')
const fs = require('node:fs')
const path = require('node:path')
const { chromium } = require('playwright')

const lab = path.resolve(__dirname, '../../.runtime/ops')
const origin = 'http://127.0.0.1:5186'
const target = origin + '/infra/ops'
const accounts = JSON.parse(fs.readFileSync(path.join(lab, 'accounts.local.json'), 'utf8'))
const api = '/admin-api/infra/ops/bootstrap'

async function check(browser, name, count) {
  const context = await browser.newContext({
    viewport: { width: 1440, height: 920 },
    reducedMotion: 'reduce'
  })
  const page = await context.newPage()
  page.setDefaultTimeout(90000)
  const errors = []
  const codes = []
  let token
  try {
    await page.route('**/*', (route) => {
      const url = new URL(route.request().url())
      return url.origin === origin || ['blob:', 'data:'].includes(url.protocol)
        ? route.continue()
        : route.abort()
    })
    page.on('pageerror', (e) => errors.push(e.name))
    page.on('response', async (res) => {
      if (new URL(res.url()).pathname === api) codes.push(res.status())
    })
    await page.goto(name === 'opsadmin' ? origin : target, {
      waitUntil: 'domcontentloaded',
      timeout: 120000
    })
    await page.locator('#account').fill(name)
    await page.locator('#password').fill(accounts[name])
    const [response] = await Promise.all([
      page.waitForResponse((r) => r.url().endsWith('/system/auth/login')),
      page.locator('.workspace-fields button[type="submit"]').click()
    ])
    const auth = await response.json()
    assert.equal(auth.code, 0, 'test login rejected')
    token = auth.data.accessToken
    await page.waitForURL((url) => url.pathname !== '/login')
    const home = page.locator('.ops-home')
    const menu = page.locator('.el-menu-item').filter({ hasText: '智能运维中心' }).first()
    if (page.url() !== target) {
      if (count) await menu.click()
      else await page.goto(target, { waitUntil: 'domcontentloaded' })
    }
    await page.waitForURL(target)
    if (count) {
      await home.getByText('4 / 4 项通过').waitFor()
      assert.equal(await home.locator('.permission').count(), count)
      assert.equal(await home.locator('.check').count(), 4)
      await menu.waitFor({ state: 'attached' })
      assert.equal(await page.locator('.el-menu-item').filter({ hasText: '数据监控' }).count(), 0)
      const checked = page.waitForResponse((r) => new URL(r.url()).pathname === api)
      await home.getByRole('button', { name: '重新检查' }).click()
      assert.equal((await (await checked).json()).code, 0)
      await home.locator('.el-button:not(.is-loading)').waitFor()
      await page.screenshot({ path: path.join(lab, name + '.png'), animations: 'disabled' })
      if (name === 'opsadmin') {
        await page.getByRole('button', { name: '切换到浅色主题' }).click()
        await page.locator('html.light .ops-home').waitFor()
        await page.screenshot({ path: path.join(lab, 'opsadmin-light.png'), animations: 'disabled' })
        await page.getByRole('button', { name: '切换到深蓝主题' }).click()
        await page.locator('html.dark .ops-home').waitFor()
      }
      await page.setViewportSize({ width: 390, height: 844 })
      await home.getByText('4 / 4 项通过').waitFor()
      assert.equal(await home.evaluate((el) => el.scrollWidth <= el.clientWidth + 1), true, 'mobile panel overflow')
      await page.screenshot({ path: path.join(lab, name + '-mobile.png'), animations: 'disabled', fullPage: true })
      assert.ok(codes.length >= 2 && codes.every((code) => code === 200))
    } else {
      await page.getByText(/访问的页面不存在|page you visited does not exist/).first().waitFor()
      assert.equal(await home.count(), 0)
      assert.equal(await page.locator('.el-menu-item').filter({ hasText: '智能运维中心' }).count(), 0)
      assert.deepEqual(codes, [])
    }
    assert.deepEqual(errors, [], 'browser page errors')
    console.log('PASS', name, 'permissions', count, 'checks', codes.length)
  } catch (error) {
    // Avoid printing form values, headers or response bodies on failures.
    console.error('FAIL', name, error.name, 'at', new URL(page.url()).pathname, 'calls', codes.length,
      'panels', await page.locator('.ops-home').count(), 'menu entries', await page.locator('.el-menu-item').count(),
      'runtime errors', errors, 'line', error.stack.match(/browser-check\.cjs:(\d+)/)?.[1])
    if (token && !page.url().includes('/login')) {
      await page.screenshot({ path: path.join(lab, 'failed-' + name + '.png'), animations: 'disabled' })
    }
    process.exitCode = 1
  } finally {
    if (token) {
      await context.request.post(origin + '/admin-api/system/auth/logout', {
        headers: { 'tenant-id': '1', Authorization: 'Bearer ' + token },
        maxRedirects: 0
      })
    }
    await context.close()
  }
}

async function main() {
  const browser = await chromium.launch({ executablePath: process.env.OPS_CHROMIUM || undefined })
  try {
    for (const [user, count] of [['opsadmin', 7], ['opsviewer', 1], ['opsguest', 0]]) {
      await check(browser, user, count)
      if (process.exitCode) break
    }
  } finally {
    await browser.close()
  }
}

main().catch((error) => {
  console.error('Browser check failed:', error.name)
  process.exitCode = 1
})
