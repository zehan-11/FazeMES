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

async function logs(page, home, token, shot) {
  const error = await page.request.get(origin + '/admin-api/infra/ops/history?metric=unsupported', {
    headers: { 'tenant-id': '1', Authorization: 'Bearer ' + token },
    maxRedirects: 0
  })
  assert.equal((await error.json()).code, 400)
  const id = error.headers()['x-trace-id']
  assert.match(id, /^[a-f0-9]{32}$/)
  const logTab = home.getByRole('tab', { name: '日志管理' })
  await logTab.click()
  const panel = home.locator('.log-panel')
  const rows = panel.locator('tr.log-row')
  await rows.first().waitFor()
  await page.waitForFunction(() => {
    const tag = document.querySelector('.log-row .el-tag')
    return tag && Number(getComputedStyle(tag).opacity) > 0.8
  })
  await shot('-logs')
  await panel.getByRole('button', { name: '异常', exact: true }).click()
  await panel.getByRole('button', { name: '更多筛选' }).click()
  await panel.getByPlaceholder('完整追踪 ID').fill(id)
  await panel.getByPlaceholder('关键词、异常类或处理方法').fill('ServiceException')
  const result = page.waitForResponse((r) => r.url().endsWith('/infra/ops/logs/search') &&
    r.request().postDataJSON()?.traceId === id)
  await panel.getByRole('button', { name: '查询', exact: true }).click()
  assert.equal((await (await result).json()).data.total, 1)
  await panel.getByText('匹配 1 条', { exact: false }).waitFor()
  await rows.first().getByRole('button', { name: '追踪' }).click()
  const detail = page.locator('.ops-log-drawer .details')
  await detail.getByText('调用堆栈').waitFor()
  await detail.locator('.timeline li').nth(2).waitFor()
  assert.ok((await detail.locator('pre').innerText()).includes('OpsHistory'))
  await page.waitForFunction(() => {
    const tag = document.querySelector('.ops-log-drawer .timeline .el-tag')
    return tag && Number(getComputedStyle(tag).opacity) > 0.8
  })
  await shot('-trace')
  await page.keyboard.press('Escape')
  await detail.waitFor({ state: 'hidden' })
  const download = page.waitForEvent('download')
  await panel.getByRole('button', { name: '导出 JSON' }).click()
  const artifact = await download
  assert.match(artifact.suggestedFilename(), /^ops-logs-.*\.json$/)
  const selected = JSON.parse(fs.readFileSync(await artifact.path(), 'utf8'))
  assert.equal(selected.length, 1)
  assert.equal(selected[0].entry.traceId, id)
  assert.ok(!JSON.stringify(selected).includes(token))
  await panel.getByRole('button', { name: '重置' }).click()
  await panel.getByText('当前及归档', { exact: true }).first().click()
  await page.locator('.el-select-dropdown__item:visible').getByText('历史归档', { exact: true }).first().click()
  await panel.getByRole('button', { name: '查询', exact: true }).click()
  await panel.locator('.archive-picker').waitFor()
  if (process.argv.includes('--archives')) {
    await rows.first().getByText('历史归档').waitFor()
    await shot('-archives')
  }
  await page.setViewportSize({ width: 390, height: 844 })
  const compact = panel.locator('.compact-logs button').first()
  if (process.argv.includes('--archives')) {
    await compact.waitFor()
    await compact.click()
    await detail.waitFor()
    await page.keyboard.press('Escape')
    await detail.waitFor({ state: 'hidden' })
  }
  await panel.getByRole('button', { name: '更多筛选' }).click()
  assert.equal(await panel.evaluate((el) => el.scrollWidth <= el.clientWidth + 1), true, 'mobile log overflow')
  await shot('-logs-mobile')
  await page.setViewportSize({ width: 1440, height: 920 })
  console.log('PASS log filters, request trace, exception frames, JSON download and responsive layout')
}

async function performance(page, home, token, shot) {
  const route = '/admin-api/mes/dashboard/production'
  const response = await page.request.get(origin + route + '?date=2026-12-16', {
    headers: { 'tenant-id': '1', Authorization: 'Bearer ' + token },
    maxRedirects: 0
  })
  assert.equal((await response.json()).code, 0)
  const tab = home.getByRole('tab', { name: '性能分析' })
  await tab.click()
  const panel = home.locator('.performance')
  await panel.locator('.charts canvas').nth(1).waitFor()
  await panel.locator('.tools .el-switch').click()
  await panel.locator('.rank').first().waitFor()
  assert.equal(await panel.locator('.reading').count(), 4)
  await shot('-performance')
  await panel.getByText('1 小时', { exact: true }).click()
  await panel.getByPlaceholder('筛选接口路径').fill(route)
  await panel.locator('.rank .path').first().click()
  await panel.locator('h2').filter({ hasText: 'GET ' + route }).waitFor()
  await panel.locator('.charts canvas').nth(1).waitFor()
  await panel.getByText('CPU 使用率', { exact: true }).first().click()
  await page.locator('.el-select-dropdown__item:visible').getByText('GC 耗时', { exact: true }).click()
  await shot('-performance-route')
  await panel.getByRole('button', { name: '优化实测' }).click()
  const report = page.locator('.ops-comparison')
  await report.getByText('50 并发', { exact: true }).click()
  await report.getByText('30 并发', { exact: true }).click()
  await report.getByText(/本档 P95 上升/).waitFor()
  await report.getByText('10 并发', { exact: true }).click()
  assert.equal(await report.locator('.measure').count(), 9)
  await shot('-comparison')
  await page.keyboard.press('Escape')
  await report.waitFor({ state: 'hidden' })
  await page.setViewportSize({ width: 390, height: 844 })
  await panel.locator('.rank').first().waitFor()
  // The shared ECharts wrapper debounces window resizing. Measure the settled chart, not its old bitmap.
  await page.waitForFunction(() => {
    const charts = [...document.querySelectorAll('.performance .charts canvas')]
    return charts.length === 2 && charts.every((canvas) => {
      const width = canvas.getBoundingClientRect().width
      return width > 100 && width <= canvas.closest('.panel').clientWidth
    })
  }, null, { timeout: 8000 })
  assert.ok(await panel.evaluate((el) => el.scrollWidth <= el.clientWidth + 2), 'mobile performance overflow')
  // The app uses an inner scroll container. Extend just the screenshot height after testing 390 x 844.
  await page.setViewportSize({ width: 390, height: 1820 })
  await panel.screenshot({ path: path.join(lab, 'opsadmin-performance-mobile.png'), animations: 'disabled' })
  await page.setViewportSize({ width: 1440, height: 920 })
  await panel.locator('.rank').first().getByRole('button', { name: /追踪/ }).click()
  const logs = home.locator('.log-panel')
  await logs.locator('tr.log-row').first().waitFor()
  assert.match(await logs.getByPlaceholder('完整追踪 ID').inputValue(), /^[a-f0-9]{32}$/)
  await logs.locator('tr.log-row').filter({ hasText: '访问' }).first().getByText('追踪').click()
  await page.locator('.ops-log-drawer').getByText('SQL 执行', { exact: true }).waitFor()
  await page.keyboard.press('Escape')
  await page.locator('.ops-log-drawer').waitFor({ state: 'hidden' })
  console.log('PASS performance ranking, charts, route, resources, comparison, mobile and trace')
}

async function reports(page, home, shot) {
  const panel = home.locator('.ops-reports')
  const viewer = panel.locator('.viewer')
  const button = (name) => panel.getByRole('button', { name, exact: true })
  const upload = async (buffer) => {
    const response = page.waitForResponse(r => new URL(r.url()).pathname.endsWith('/reports/verify'))
    const choose = page.waitForEvent('filechooser')
    await button('读取 JSON').click()
    await (await choose).setFiles({ name: 'snapshot.json', mimeType: 'application/json', buffer })
    return (await (await response).json()).data
  }
  const create = async (type) => {
    const pending = page.waitForResponse(r => new URL(r.url()).pathname.endsWith('/reports') && r.request().method() === 'POST')
    await button('生成报告').click()
    const result = await (await pending).json()
    assert.equal(result.code, 0, 'generation failed')
    const saved = result.data
    assert.equal(saved.document.report.type, type)
    await viewer.getByText('历史记录已核验').waitFor()
    await viewer.getByText(saved.document.sha256).waitFor()
    await shot('-report-' + type.toLowerCase())
    const download = page.waitForEvent('download')
    await button('导出 JSON').click()
    const file = await download
    assert.equal(file.suggestedFilename(), 'ops-report-' + saved.id + '.json')
    const bytes = fs.readFileSync(await file.path())
    assert.deepEqual(JSON.parse(bytes.toString('utf8')), saved.document, 'download changed fields')
    const preview = await upload(bytes)
    assert.ok(preview?.valid)
    assert.deepEqual(preview.document, saved.document, 'preview mismatch')
    await viewer.getByText('文件校验通过').waitFor()
    assert.equal(await viewer.getByText('查看关联告警').count(), 0)
    await shot('-verified-' + type.toLowerCase())
    await page.setViewportSize({width:390,height:844})
    assert.ok(await panel.evaluate(el => el.scrollWidth <= el.clientWidth + 1), 'mobile report overflow')
    assert.ok(await viewer.evaluate(el => el.scrollWidth <= el.clientWidth + 1), 'mobile details overflow')
    await shot('-mobile-' + type.toLowerCase())
    await page.setViewportSize({width:1440,height:920})
    if (type === 'MONITOR') {
      // Change one value in the file without JS reformatting every double (e.g. 1.0 as 1).
      const changed = bytes.toString('utf8').replace(/"threads":(\d+)\.0\b/,
        (_, n) => '"threads":' + (Number(n) + 1) + '.0')
      assert.equal(JSON.parse(changed).report.monitor.metrics.threads, saved.document.report.monitor.metrics.threads + 1)
      const denied = await upload(Buffer.from(changed))
      assert.equal(denied.valid, false)
      await panel.getByText(/摘要不一致/).waitFor()
      assert.equal(await viewer.locator('.report-preview').count(), 0)
      await shot('-report-invalid')
    } else {
      await button('关闭文件预览').click()
    }
    await panel.getByRole('button', { name:'刷新报告记录' }).click()
    const entry = panel.locator('.entries button').filter({hasText:'#' + saved.id + ' ·'})
    await entry.click()
    await viewer.getByText('历史记录已核验').waitFor()
    await viewer.getByText(saved.document.sha256).waitFor()
    console.log('PASS generated, downloaded, inspected, mobile and history', type, saved.id)
    return saved.document.report
  }
  const overview = home.locator('.highlights')
  await overview.locator('button.entry').first().waitFor()
  await shot('-overview7')
  await overview.getByRole('button', {name:'监控报告'}).click()
  await create('MONITOR')
  await home.getByRole('tab',{name:'运行概览'}).click()
  await overview.locator('button.entry:not(.incident-summary)').first().click()
  const performance = home.locator('.performance')
  await performance.getByText('返回全部接口').waitFor()
  await performance.getByText('30 分钟',{exact:true}).click()
  await performance.getByRole('button',{name:'全接口报告'}).click()
  await panel.locator('.el-radio-button.is-active').getByText('30 分钟').waitFor()
  const perf = await create('PERFORMANCE')
  assert.equal(perf.performance.range,'30m')
  await panel.locator('.kinds button').filter({hasText:'故障诊断'}).click()
  const incident = await create('DIAGNOSIS')
  const event = incident.diagnosis.alert
  await button('查看关联告警').click()
  const drawer = page.locator('.ops-alert-drawer')
  await drawer.getByText('告警详情 #' + event.id).waitFor()
  await drawer.getByRole('button', {name:new RegExp('#' + incident.diagnosis.diagnosisId + ' · ')}).click()
  await home.locator('.ops-agent .history-note').waitFor()
  await home.locator('.ops-agent').getByRole('button',{name:'故障报告'}).click()
  await panel.locator('.source').getByText(new RegExp('记录 #' + incident.diagnosis.diagnosisId + ' ·')).first().waitFor()
  await home.getByRole('tab',{name:'运行概览'}).click()
  await overview.getByRole('button',{name:'询问运维助手'}).click()
  await home.locator('.ops-agent .history-note').waitFor()
  console.log('PASS overview, performance scope, alert and diagnosis links, rejected altered file')
}

async function agent(page, home, shot, down, resume) {
  const tab = home.getByRole('tab', { name: '运维助手' })
  const panel = home.locator('.ops-agent')
  const turn = panel.locator('.turn').last()
  const drawer = page.locator('.ops-alert-drawer')
  const ask = async click => {
    const response = page.waitForResponse(r => new URL(r.url()).pathname.endsWith('/agent/ask'), { timeout: 40000 })
    await click()
    const data = await (await response).json()
    assert.equal(data.code, 0, 'agent request failed')
    assert.equal(data.data.result.status, 'AI', 'real model required')
    await turn.getByText(new RegExp('#' + data.data.id + ' · ')).first().waitFor()
    await turn.locator('.model').waitFor()
    return data.data
  }
  if (down) {
    await home.getByRole('tab', { name: /告警中心/ }).click()
    const row = home.locator('.incident').filter({ hasText: '#' + down + ' · 服务不可用' })
    await row.getByText('Redis 演练实例').waitFor()
    await row.click()
    const result = await ask(() => drawer.getByRole('button', { name:'AI 诊断' }).click())
    assert.equal(result.evidence.plan.incident, Number(down))
    assert.match(result.evidence.summary, /尚未恢复/)
    await turn.locator('.answer-head').getByText('严重').waitFor()
    await shot('-agent-down')
    const trace = turn.locator('button.fact').filter({ hasText:'告警生命周期日志' })
    if (!await trace.isVisible()) await turn.locator('.evidence summary').click()
    await trace.click()
    await home.locator('tr.log-row').filter({ hasText:'告警触发' }).first().waitFor()
    console.log('PASS alert drawer -> AI diagnosis -> lifecycle log', down, result.id)
    return
  }
  await tab.click()
  await panel.getByText('现在想排查什么？').waitFor()
  if (process.argv.includes('--offline')) {
    await panel.locator('.examples button').filter({hasText:'运行概览'}).click()
    await turn.getByText(/本地模型不可用，AI 分析未完成/).waitFor()
    assert.equal(await turn.locator('.model').count(), 0)
    assert.ok(await turn.locator('.fact').count() > 0)
    assert.ok(await turn.locator('.hypothesis').count() > 0)
    await shot('-agent-offline')
    console.log('PASS model unavailable, visible evidence and rule-based guidance')
    return
  }
  if (resume) {
    await panel.locator('.recent button').filter({ hasText:'故障诊断 · #' + resume }).first().click()
    await turn.locator('.history-note').waitFor()
    const result = await ask(() => turn.getByRole('button', { name:'重新验证恢复' }).click())
    assert.equal(result.evidence.plan.incident, Number(resume))
    assert.match(result.evidence.verification, /连续正常 3\/3/)
    await shot('-agent-recovered')
    const recovery = turn.locator('button.fact').filter({ hasText:'恢复判定' })
    if (!await recovery.isVisible()) await turn.locator('.evidence summary').click()
    await recovery.click()
    await drawer.getByText('告警恢复', { exact:true }).waitFor()
    await drawer.getByRole('button', { name: new RegExp('#' + result.id + ' · AI 分析') }).click()
    await panel.locator('.turn').first().locator('.history-note').waitFor()
    console.log('PASS restored incident, follow-up, alert and saved answer', resume, result.id)
    return
  }
  await shot('-agent')
  await ask(() => panel.locator('.examples button').filter({hasText:'运行概览'}).click())
  await shot('-agent-status')
  const input = panel.getByPlaceholder(/输入运维问题/)
  await input.fill('最近半小时哪个接口最慢？')
  const result = await ask(() => input.press('Enter'))
  assert.equal(result.evidence.plan.range, '30m')
  await turn.locator('.fact').first().click()
  await home.locator('.performance .el-radio-button.is-active').getByText('30 分钟').waitFor()
  await home.locator('.performance').getByText('返回全部接口').waitFor()
  await tab.click()
  await input.fill('最近一小时磁盘使用率趋势如何？')
  await ask(() => panel.getByRole('button',{name:'发送'}).click())
  await turn.locator('button.fact').filter({hasText:'有效点'}).first().click()
  await home.locator('.trend .el-radio-button.is-active').getByText('1 小时').waitFor()
  await tab.click()
  await turn.locator('.tools summary').click()
  await turn.getByText('历史曲线').waitFor()
  await page.setViewportSize({width:390,height:844})
  assert.ok(await panel.evaluate(el=>el.scrollWidth<=el.clientWidth+1), 'mobile assistant overflow')
  await input.fill('登录 Redis 正常吗？')
  await panel.getByRole('button',{name:'发送'}).click({trial:true, timeout:4500})
  await shot('-agent-mobile')
  const service = await ask(() => panel.getByRole('button',{name:'发送'}).click())
  assert.equal(service.evidence.plan.target, 'redis')
  await panel.getByRole('button',{name:'新对话'}).click()
  await panel.locator('.welcome').waitFor()
  await panel.locator('.recent button').first().click()
  await turn.locator('.history-note').waitFor()
  console.log('PASS assistant status, ranking, chart, evidence links, mobile and history')
}

async function alerts(page, home, shot, demo) {
  await home.getByRole('tab', { name: /告警中心/ }).click()
  const panel = home.locator('.ops-alerts')
  const drawer = page.locator('.ops-alert-drawer')
  await panel.locator('.list-top').waitFor()
  if (demo) {
    assert.match(demo, /^\d+$/)
    const row = panel.locator('.incident').filter({ hasText: '#' + demo + ' · 服务不可用' })
    await row.getByText('Redis 演练实例').waitFor()
    await shot('-alerts-down')
    await row.click()
    await drawer.getByText(/连接失败|检查超时/).first().waitFor()
    const ack = page.waitForResponse((r) => new URL(r.url()).pathname.endsWith('/alerts/acknowledge'))
    await drawer.getByRole('button', { name: '确认告警' }).click()
    assert.equal((await (await ack).json()).data.state, 'ACKNOWLEDGED')
    await drawer.getByText('管理员确认', { exact: true }).waitFor()
    assert.ok(await drawer.evaluate(el => el.clientHeight >= innerHeight * 0.9), 'drawer clipped by panel')
    await shot('-alerts-acknowledged')
    await drawer.getByRole('button', { name: '关联日志' }).click()
    await home.locator('tr.log-row').filter({ hasText: '告警确认' }).first().waitFor()
    await shot('-alerts-trace')
    console.log('PASS confirmed live outage in browser and followed alert trace')
    return
  }
  await panel.getByText('告警规则', { exact: true }).click()
  await panel.locator('.rule').last().waitFor()
  assert.equal(await panel.locator('.rule').count(), 10)
  await shot('-alert-rules')
  const editable = panel.locator('.rule').getByRole('button', { name: '配置', exact: true }).first()
  await editable.click()
  await page.locator('.ops-policy').waitFor()
  await page.getByRole('button', { name: '取消', exact: true }).last().click()
  await panel.getByText('已恢复', { exact: true }).click()
  await panel.locator('.list-top').waitFor()
  if (process.argv.includes('--alerts')) {
    const row = panel.locator('.incident').filter({ hasText: 'Redis 演练实例' }).first()
    await row.waitFor()
    await shot('-alert-history')
    const loadIncident = page.waitForResponse(r => new URL(r.url()).pathname.endsWith('/alerts/detail'))
    await row.click()
    const saved = (await (await loadIncident).json()).data.event
    assert.ok(saved.recoveredAt && saved.evidence.subject === 'demoRedis')
    await drawer.getByText('告警恢复', { exact: true }).waitFor()
    assert.ok(await drawer.evaluate(el => el.clientHeight >= innerHeight * 0.9), 'history drawer clipped')
    // Automatic recovery can happen without a manual acknowledgement.
    assert.equal(await drawer.getByText('管理员确认', { exact: true }).count(), saved.acknowledgedAt ? 1 : 0)
    assert.equal(await drawer.getByRole('button', { name: '确认告警' }).count(), 0)
    await shot('-alert-detail')
    await page.setViewportSize({ width: 390, height: 844 })
    assert.ok(await drawer.evaluate(el => el.scrollWidth <= el.clientWidth + 1), 'mobile alert drawer overflow')
    await page.keyboard.press('Escape')
    await drawer.waitFor({ state: 'hidden' })
    assert.ok(await home.evaluate(el => el.scrollWidth <= el.clientWidth + 1), 'mobile alert list overflow')
    await shot('-alert-mobile')
    await page.setViewportSize({ width: 1440, height: 920 })
  }
  console.log('PASS rule list and alert history', process.argv.includes('--alerts') ? 'with recovered service and mobile details' : '')
}

async function monitor(page, home, name, token) {
  await home.locator('.trend canvas').first().waitFor()
  assert.equal(await home.locator('.reading').count(), 4)
  assert.equal(await home.locator('.service-line').count(), 5)
  await home.getByText(/未接入.*Nginx.*RabbitMQ/).waitFor()
  const shot = (suffix) => page.screenshot({ path: path.join(lab, name + suffix + '.png'), animations: 'disabled' })
  await shot('')
  if (name === 'opsadmin') {
    await page.getByRole('button', { name: '切换到浅色主题' }).click()
    await page.locator('html.light .ops-home').waitFor()
    await shot('-light')
    await page.getByRole('button', { name: '切换到深蓝主题' }).click()
    await page.locator('html.dark .ops-home').waitFor()
    const toggle = home.locator('.el-switch')
    await toggle.click()
    await home.getByText(/自动刷新已暂停/).waitFor()
    const stamp = home.locator('header p')
    const paused = await stamp.innerText()
    // Wait longer than the polling period to distinguish pause from a UI-only toggle.
    await page.waitForTimeout(5300)
    assert.equal(await stamp.innerText(), paused)
    const history = (metric, range) => page.waitForResponse((res) => {
      const url = new URL(res.url())
      return url.pathname.endsWith('/infra/ops/history') && url.searchParams.get('metric') === metric &&
        url.searchParams.get('range') === range
    })
    const memory = history('memory', '15m')
    await home.getByRole('button', { name: '查看物理内存历史趋势' }).click()
    assert.equal((await (await memory).json()).data.metric, 'memory')
    for (const [label, range] of [['1 小时', '1h'], ['24 小时', '24h'], ['7 天', '7d']]) {
      const pending = history('memory', range)
      await home.getByText(label, { exact: true }).click()
      const series = (await (await pending).json()).data
      assert.ok(series.range === range && series.points.length > 0)
    }
    await toggle.click()
    await home.getByText(/自动刷新已暂停/).waitFor({ state: 'hidden' })
    await page.waitForFunction((previous) => {
      const text = document.querySelector('.ops-home header p')?.innerText
      return text && text !== previous
    }, paused)
    await home.getByText('查看详情').click()
    await home.locator('.el-table__body tr').first().waitFor()
    if (process.argv.includes('--recovered')) {
      const backend = home.locator('.service-line').filter({ hasText: 'MES 后端' })
      await backend.locator('span.UP').waitFor()
      assert.ok(await backend.locator('.strip .DOWN').count() > 0, 'no recent backend outage')
      await backend.getByText(/最近异常/).waitFor()
    }
    await shot('-services')
    await home.getByText('只看异常').click()
    if (process.argv.includes('--recovered')) {
      const failedRows = home.locator('.el-table__body tr').filter({ hasText: 'MES 后端' })
      await failedRows.first().waitFor()
      assert.equal(await failedRows.filter({ hasText: '正常' }).count(), 0)
    }
    await home.getByRole('tab', { name: '数据库与缓存' }).click()
    await home.getByText('SQL 执行统计').first().waitFor()
    await home.locator('.el-table__body tr').first().waitFor()
    await shot('-database')
    await logs(page, home, token, shot)
    await performance(page, home, token, shot)
    await alerts(page, home, shot)
  } else {
    assert.equal(await home.getByRole('tab', { name: /告警中心/ }).count(), 0)
    assert.equal(await home.getByRole('tab', { name: '运维助手' }).count(), 0)
    assert.equal(await home.getByRole('tab', { name: '运维报告' }).count(), 0)
    assert.equal(await home.locator('.highlights .digest').count(), 0)
    assert.equal(await home.getByRole('tab', { name: '性能分析' }).count(), 0)
    assert.equal(await home.getByRole('tab', { name: '日志管理' }).count(), 0)
  }
  await home.getByRole('tab', { name: '环境与权限' }).click()
}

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
    if (process.argv.includes('--reports')) {
      const shot = suffix => page.screenshot({ path: path.join(lab, name + suffix + '.png'), animations:'disabled' })
      await reports(page, home, shot)
      assert.deepEqual(errors, [], 'browser page errors')
      return
    }
    if (process.argv.includes('--agent')) {
      const value = key => process.argv.includes(key) ? process.argv[process.argv.indexOf(key)+1] : null
      const shot = suffix => page.screenshot({ path: path.join(lab, name + suffix + '.png'), animations:'disabled' })
      await agent(page, home, shot, value('--down'), value('--resume'))
      assert.deepEqual(errors, [], 'browser page errors')
      return
    }
    if (process.argv.includes('--demo')) {
      const shot = suffix => page.screenshot({ path: path.join(lab, name + suffix + '.png'), animations: 'disabled' })
      await alerts(page, home, shot, process.argv[process.argv.indexOf('--demo') + 1])
      assert.deepEqual(errors, [], 'browser page errors')
      return
    }
    if (count) {
      await monitor(page, home, name, token)
      await home.getByText('4 / 4 项通过').waitFor()
      assert.equal(await home.locator('.permission').count(), count)
      assert.equal(await home.locator('.check').count(), 4)
      await menu.waitFor({ state: 'attached' })
      assert.equal(await page.locator('.el-menu-item').filter({ hasText: '数据监控' }).count(), 0)
      const checked = page.waitForResponse((r) => new URL(r.url()).pathname === api)
      await home.getByRole('button', { name: '重新检查' }).click()
      assert.equal((await (await checked).json()).code, 0)
      await home.locator('.ops-access .el-button:not(.is-loading)').waitFor()
      await page.setViewportSize({ width: 390, height: 844 })
      await home.getByText('4 / 4 项通过').waitFor()
      await page.waitForFunction(() => {
        const el = document.querySelector('.ops-home')
        return el && el.clientWidth <= 390 && el.scrollWidth <= el.clientWidth + 1
      }, null, { timeout: 8000 })
      assert.equal(await home.evaluate((el) => el.scrollWidth <= el.clientWidth + 1), true, 'mobile access overflow')
      await home.getByRole('tab', { name: '运行概览' }).click()
      await home.locator('.trend canvas').first().waitFor()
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
      if (process.exitCode || ['--demo','--agent','--reports'].some(flag=>process.argv.includes(flag))) break
    }
  } finally {
    await browser.close()
  }
}

main().catch((error) => {
  console.error('Browser check failed:', error.name)
  process.exitCode = 1
})
