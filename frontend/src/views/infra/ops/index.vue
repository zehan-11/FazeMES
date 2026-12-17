<template>
  <main class="ops-home">
    <header class="row">
      <div>
        <h1>智能运维中心</h1>
        <p v-if="tab === 'reports'" class="muted"
          >{{ overview?.instanceId || '当前实例' }} · 历史快照与 JSON 一致性校验</p
        >
        <p v-else-if="tab === 'agent'" class="muted"
          >{{ overview?.instanceId || '当前实例' }} · 本地模型与只读运维工具</p
        >
        <p v-else-if="tab === 'alerts'" class="muted"
          >{{ alerts?.instance || '当前实例' }} · 每 5 秒刷新告警</p
        >
        <p v-else-if="tab === 'logs'" class="muted"
          >{{ overview?.instanceId || '当前实例' }} · Log4j2 分类日志</p
        >
        <p v-else-if="tab === 'performance'" class="muted"
          >{{ overview?.instanceId || '当前实例' }} · 接口性能与同期资源消耗</p
        >
        <p v-else class="muted"
          >{{ overview?.instanceId || '当前实例' }} ·
          {{ sample ? '最后采样 ' + formatDate(sample.sampledAt) : '等待读取运行数据' }}</p
        >
      </div>
      <div v-if="liveTabs.includes(tab)" class="row actions">
        <el-switch v-model="automatic" active-text="每 5 秒刷新" aria-label="自动刷新" />
        <el-button :loading="manual" @click="refresh(true)"
          ><Icon v-if="!manual" icon="ep:refresh" class="mr-6px" />刷新</el-button
        >
      </div>
    </header>
    <el-tabs v-model="tab" class="navigation">
      <el-tab-pane v-for="(label, key) in tabs" :key="key" :name="key">
        <template #label>
          {{ label }}
          <span v-if="key === 'alerts' && (alerts?.active || alertFailure)" class="alert-count">{{
            alertFailure ? '!' : alerts?.active
          }}</span>
        </template>
      </el-tab-pane>
    </el-tabs>
    <OpsAgent
      v-if="agentMounted && canUseAgent"
      v-show="tab === 'agent'"
      :task="agentTask"
      :can-report="canReport"
      @report="(id) => openReport({ type: 'DIAGNOSIS', diagnosisId: id })"
      @evidence="openEvidence"
    />
    <OpsReports
      v-if="tab === 'reports' && canReport"
      :initial="reportInput"
      :can-performance="canReadPerformance"
      :can-agent="canUseAgent"
      @incident="openIncident"
      @diagnosis="(id) => openAgent(id, true)"
      @agent="tab = 'agent'"
    />
    <OpsAccess v-else-if="tab === 'access'" />
    <OpsAlerts
      v-else-if="tab === 'alerts' && canReadAlerts"
      :current="alerts"
      :failed="alertFailure"
      :can-trace="canReadLogs"
      :can-diagnose="canUseAgent"
      :initial-id="alertId"
      @diagnose="openAgent"
      @trace="openTrace"
      @refresh="refreshAlerts"
    />
    <OpsLogs v-else-if="tab === 'logs' && canReadLogs" :initial-trace="trace" :filter="logFilter" />
    <OpsPerformance
      v-else-if="tab === 'performance' && canReadPerformance"
      :initial-route="apiRoute"
      :initial-range="apiRange"
      :can-trace="canReadLogs"
      :can-report="canReport"
      @report="(range) => openReport({ type: 'PERFORMANCE', range })"
      @trace="openTrace"
    />
    <template v-else-if="tab !== 'agent'">
      <el-alert
        v-if="warning"
        :type="failed ? 'error' : 'warning'"
        :title="warning"
        show-icon
        :closable="false"
      />
      <el-skeleton v-if="!overview && !failed" animated :rows="8" />
      <OpsServices
        v-if="tab === 'services' && overview"
        :services="overview.services"
        :fresh="fresh"
      />
      <template v-else-if="sample && overview">
        <OpsDatabase v-if="tab === 'database'" :sample="sample" />
        <template v-else>
          <OpsHighlights
            ref="highlights"
            :overview="overview"
            :fresh="fresh && overview.now - sample.sampledAt <= 15000"
            :alerts="alerts"
            :alert-failure="alertFailure"
            :can-alert="canReadAlerts"
            :can-performance="canReadPerformance"
            :can-agent="canUseAgent"
            :can-report="canReport"
            @services="tab = 'services'"
            @incident="openIncident"
            @route="openPerformance"
            @agent="tab = 'agent'"
            @report="openReport({ type: 'MONITOR' })"
          />
          <div class="cards">
            <button
              v-for="card in cards"
              :key="card.key"
              type="button"
              class="panel reading"
              :aria-pressed="metric === card.key"
              :aria-label="'查看' + card.name + '历史趋势'"
              @click="metric = card.key"
            >
              <span class="row"
                ><span>{{ card.name }}</span
                ><Icon :icon="card.icon" :size="19"
              /></span>
              <strong>{{ percent(sample.metrics[card.key]) }}</strong>
              <span class="bar"
                ><i
                  v-if="sample.metrics[card.key] != null"
                  :style="{ width: percent(sample.metrics[card.key]) }"
                ></i
              ></span>
              <span class="muted">{{ card.extra }}</span>
            </button>
          </div>
          <div class="overview-grid">
            <OpsTrend v-model="metric" :initial-range="metricRange" :refresh-at="overview.now" />
            <OpsServices
              :services="overview.services"
              compact
              :fresh="fresh"
              @details="tab = 'services'"
            />
            <section class="panel">
              <div class="row"
                ><h2>JVM 与线程</h2
                ><span class="muted"
                  >Java {{ sample.server.javaVersion }} · 已运行
                  {{ duration(sample.server.uptimeMillis) }}</span
                ></div
              >
              <dl>
                <div v-for="(value, label) in jvm" :key="label"
                  ><dt>{{ label }}</dt
                  ><dd>{{ value ?? '—' }}</dd></div
                >
              </dl>
              <p class="muted"
                >{{ sample.server.jvmName }} · {{ sample.server.osName }}
                {{ sample.server.osArch }}</p
              >
            </section>
            <section class="panel disks">
              <div class="row"
                ><h2>磁盘空间</h2
                ><span class="muted">{{
                  sample.diskAt ? formatDate(sample.diskAt, 'HH:mm:ss') + ' 采集' : '待采集'
                }}</span></div
              >
              <div v-for="disk in sample.server.disks" :key="disk.root" class="disk">
                <div class="row"
                  ><b>{{ disk.root }}</b
                  ><span>{{ percent(diskUsage(disk)) }}</span></div
                >
                <span class="bar"
                  ><i
                    v-if="diskUsage(disk) != null"
                    :style="{ width: percent(diskUsage(disk)) }"
                  ></i
                ></span>
                <span class="muted">可用 {{ bytes(disk.usable) }} / {{ bytes(disk.total) }}</span>
              </div>
            </section>
          </div>
        </template>
      </template>
    </template>
  </main>
</template>

<script setup lang="ts">
import { getOpsOverview, type OpsOverview, type ApiRoute } from '@/api/infra/ops'
import type { EvidenceLink } from '@/api/infra/ops/agent'
import type { ReportInput } from '@/api/infra/ops/reports'
import { getAlerts, type AlertPage } from '@/api/infra/ops/alerts'
import { ElNotification } from 'element-plus'
import { formatDate } from '@/utils/formatTime'
import { checkPermi } from '@/utils/permission'
import OpsAccess from './OpsAccess.vue'
import OpsAlerts from './OpsAlerts.vue'
import OpsAgent from './OpsAgent.vue'
import OpsHighlights from './OpsHighlights.vue'
import OpsReports from './OpsReports.vue'
import OpsLogs from './OpsLogs.vue'
import OpsPerformance from './OpsPerformance.vue'
import OpsDatabase from './OpsDatabase.vue'
import OpsServices from './OpsServices.vue'
import OpsTrend from './OpsTrend.vue'
import { bytes, duration, percent } from './format'

defineOptions({ name: 'InfraOps' })
const liveTabs = ['overview', 'database', 'services']
const highlights = ref<InstanceType<typeof OpsHighlights>>()
const canReport = computed(
  () => checkPermi(['infra:ops:monitor']) && checkPermi(['infra:ops:report'])
)
const canReadLogs = computed(() => checkPermi(['infra:ops:log']))
const canReadAlerts = computed(() => checkPermi(['infra:ops:alert']))
const canReadPerformance = computed(() => checkPermi(['infra:ops:performance']))
const canUseAgent = computed(
  () =>
    canReadAlerts.value &&
    canReadLogs.value &&
    canReadPerformance.value &&
    checkPermi(['infra:ops:monitor']) &&
    checkPermi(['infra:ops:agent'])
)
const tabs = computed(() => ({
  overview: '运行概览',
  database: '数据库与缓存',
  services: '服务状态',
  ...(canReadPerformance.value ? { performance: '性能分析' } : {}),
  ...(canReadLogs.value ? { logs: '日志管理' } : {}),
  ...(canReadAlerts.value ? { alerts: '告警中心' } : {}),
  ...(canUseAgent.value ? { agent: '运维助手' } : {}),
  ...(canReport.value ? { reports: '运维报告' } : {}),
  access: '环境与权限'
}))
const tab = ref('overview')
const agentMounted = ref(false)
const agentTask = shallowRef<{ id: number; history: boolean }>()
const alertId = ref<number>()
const logFilter = shallowRef<{ category: string; from: number; to: number }>()
const metricRange = ref<string>()
const apiRange = ref<string>()
const apiRoute = shallowRef<ApiRoute>()
const reportInput = shallowRef<ReportInput>()
function openReport(input: ReportInput) {
  if (!canReport.value) return
  reportInput.value = input
  tab.value = 'reports'
}
function openIncident(id?: number) {
  if (!canReadAlerts.value) return
  alertId.value = id
  tab.value = 'alerts'
}
function openPerformance(route?: ApiRoute) {
  if (!canReadPerformance.value) return
  apiRoute.value = route
  apiRange.value = '15m'
  tab.value = 'performance'
}
function openAgent(id: number, history = false) {
  if (!canUseAgent.value) return
  agentTask.value = { id, history }
  tab.value = 'agent'
}
function openEvidence(fact: EvidenceLink, at: number) {
  const key = fact.key
  if (fact.destination === 'logs' && key) {
    if (/^[0-9a-f]{32}$/.test(key)) return openTrace(key)
    const minutes: Record<string, number> = {
      '15m': 15,
      '30m': 30,
      '1h': 60,
      '6h': 360,
      '24h': 1440,
      '7d': 10080
    }
    logFilter.value = { category: key, from: at - minutes[fact.range] * 60000, to: at }
  }
  if (fact.destination === 'alerts') alertId.value = key ? Number(key) : undefined
  if (fact.destination === 'performance' && key) {
    const [method, route] = key.split(' ')
    apiRoute.value = { method, route }
    apiRange.value = fact.range
  }
  if (fact.destination === 'metric') {
    metric.value = key || 'cpu'
    metricRange.value = fact.range
    tab.value = 'overview'
    return
  }
  tab.value = fact.destination
}
const trace = ref('')
function openTrace(id: string) {
  if (!canReadLogs.value) return
  trace.value = id
  tab.value = 'logs'
}
watch(tab, (value) => {
  if (value === 'agent') agentMounted.value = true
  if (value !== 'logs') {
    trace.value = ''
    logFilter.value = undefined
  }
  if (value !== 'alerts') alertId.value = undefined
  if (value !== 'reports') reportInput.value = undefined
  if (value !== 'overview') metricRange.value = undefined
  if (value !== 'performance') {
    apiRange.value = undefined
    apiRoute.value = undefined
  }
})
const overview = shallowRef<OpsOverview>()
const sample = computed(() => overview.value?.sample)
const metric = ref('cpu')
const automatic = ref(true)
const failed = ref(false)
const manual = ref(false)
const fresh = computed(() => automatic.value && !failed.value)
const sources: Record<string, string> = {
  disk: '磁盘',
  threads: '线程',
  redis: 'Redis',
  database: '连接池',
  storage: '历史存储'
}
const warning = computed(() => {
  if (failed.value) return '刷新失败，当前页面可能保留上一次的数据。请检查登录状态和服务连接。'
  if (!automatic.value) return '自动刷新已暂停，页面保留上次读取的结果。'
  if (!overview.value) return ''
  if (!sample.value) return '采集器正在等待首个样本。'
  if (overview.value.now - sample.value.sampledAt > 15000)
    return '最近采样已超过 15 秒，请检查采集器状态。'
  if (sample.value.unavailable.length)
    return (
      '暂时无法采集或写入 · ' +
      sample.value.unavailable.map((key) => sources[key] || key).join('、')
    )
  return ''
})
const cards = computed(() => {
  const s = sample.value
  if (!s) return []
  const m = s.metrics
  const host = s.server
  return [
    {
      key: 'cpu',
      name: '系统 CPU',
      icon: 'ep:cpu',
      extra: host.processors + ' 核 · 进程 ' + percent(m.processCpu)
    },
    {
      key: 'memory',
      name: '物理内存',
      icon: 'ep:monitor',
      extra: '可用 ' + bytes(host.physicalMemoryFree) + ' / ' + bytes(host.physicalMemoryTotal)
    },
    {
      key: 'heap',
      name: 'JVM 堆内存',
      icon: 'ep:box',
      extra: bytes(host.heapUsed) + ' / ' + bytes(host.heapMax)
    },
    {
      key: 'poolUsage',
      name: '连接池使用率',
      icon: 'ep:connection',
      extra: '活跃 ' + (m.connections ?? '—') + ' · 等待 ' + (m.waiting ?? '—')
    }
  ]
})
const jvm = computed(() => {
  const snapshot = sample.value
  if (!snapshot) return {}
  const { metrics: m, server: s } = snapshot
  return {
    '活跃 / 峰值线程': s.liveThreads + ' / ' + s.peakThreads,
    阻塞线程: m.blocked,
    死锁线程: m.deadlocked,
    '累计 GC': s.gcCount + ' 次',
    'GC 总耗时': s.gcMillis + ' ms',
    '本周期 GC':
      m.gcDelta == null || m.gcTimeDelta == null
        ? '—'
        : m.gcDelta + ' 次 / ' + m.gcTimeDelta + ' ms',
    已提交堆内存: bytes(s.heapCommitted),
    非堆内存: bytes(s.nonHeapUsed),
    已加载类: s.loadedClasses
  }
})
const diskUsage = (d: { total: number; usable: number }) =>
  d.total > 0 && d.usable >= 0 ? 100 * (1 - d.usable / d.total) : undefined
let running = false
let timer: number | undefined
async function refresh(explicit = false) {
  if (
    running ||
    (!explicit && (!automatic.value || document.hidden || !liveTabs.includes(tab.value)))
  )
    return
  running = true
  manual.value = explicit
  if (explicit) {
    void highlights.value?.refresh(true)
    void refreshAlerts()
  }
  try {
    const data = await getOpsOverview()
    if (explicit || automatic.value) overview.value = data
    failed.value = false
  } catch {
    failed.value = true
  } finally {
    running = false
    manual.value = false
  }
}
const alerts = shallowRef<AlertPage>()
const alertFailure = ref(false)
let readingAlerts = false
let lastAlertId = 0
async function refreshAlerts() {
  if (!canReadAlerts.value || readingAlerts || document.hidden) return
  readingAlerts = true
  try {
    const data = await getAlerts()
    const newest = data.items[0]
    if (alerts.value && newest && newest.id > lastAlertId) {
      ElNotification({
        type: newest.severity === 'CRITICAL' ? 'error' : 'warning',
        title: '新告警 #' + newest.id,
        message: newest.evidence.name + ' · ' + newest.evidence.subject,
        onClick: () => (tab.value = 'alerts')
      })
    }
    lastAlertId = Math.max(lastAlertId, newest?.id || 0)
    alerts.value = data
    alertFailure.value = false
  } catch {
    alertFailure.value = true
  } finally {
    readingAlerts = false
  }
}
const poll = () => {
  void refresh()
  void refreshAlerts()
}
const start = () => {
  if (timer != null) return
  document.addEventListener('visibilitychange', poll)
  timer = window.setInterval(poll, 5000)
  poll()
}
const stop = () => {
  document.removeEventListener('visibilitychange', poll)
  window.clearInterval(timer)
  timer = undefined
}
watch([automatic, tab], poll)
onMounted(start)
onActivated(start)
onDeactivated(stop)
onBeforeUnmount(stop)
</script>

<style scoped lang="scss">
.ops-home {
  max-width: 1480px;
  margin: 0 auto;
  padding: clamp(4px, 1.25vw, 18px);
  color: var(--el-text-color-primary);
  :deep(h1),
  :deep(h2),
  :deep(h3) {
    margin: 0;
    font-weight: 600;
  }
  h1 {
    font-size: 24px;
    letter-spacing: 0.02em;
  }
  :deep(h2) {
    font-size: 17px;
  }
  :deep(h3) {
    font-size: 15px;
  }
  :deep(p) {
    margin: 6px 0;
    line-height: 1.6;
  }
  :deep(.muted) {
    font-size: 13px;
    color: var(--el-text-color-regular);
    font-weight: 400;
  }
  :deep(.row) {
    display: flex;
    align-items: center;
    justify-content: space-between;
    flex-wrap: wrap;
    gap: 12px;
  }
  :deep(.panel) {
    min-width: 0;
    padding: 18px 20px;
    border-radius: var(--fm-panel-radius);
    background: var(--fm-card-glass), var(--fm-card);
    backdrop-filter: var(--fm-card-filter);
    border: 1px solid var(--fm-line);
  }
  :deep(dl) {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 18px 10px;
    margin: 20px 0;
  }
  :deep(dt) {
    font-size: 13px;
    color: var(--el-text-color-regular);
  }
  :deep(dd) {
    font-size: 16px;
    font-weight: 600;
    margin: 5px 0 0;
    overflow-wrap: anywhere;
  }
  :deep(.panel),
  :deep(.muted) {
    font-variant-numeric: tabular-nums;
  }
  > :deep(.panel + .panel) {
    margin-top: 16px;
  }
  > .el-alert {
    margin-bottom: 14px;
  }
}
.navigation {
  margin: 10px 0 16px;
}
.alert-count {
  padding: 1px 6px;
  margin-left: 6px;
  color: var(--el-color-white);
  background: var(--el-color-danger);
  border-radius: 10px;
  font-size: 12px;
  line-height: 16px;
}
.navigation :deep(.el-tabs__header) {
  margin-bottom: 0;
}
.actions :deep(.el-switch__label) {
  color: var(--el-text-color-primary);
}
.cards,
.overview-grid {
  display: grid;
  gap: 16px;
}
.cards {
  grid-template-columns: repeat(4, minmax(0, 1fr));
  margin-bottom: 16px;
}
.overview-grid {
  grid-template-columns: minmax(0, 1.75fr) minmax(330px, 1fr);
}
.reading {
  cursor: pointer;
  text-align: left;
  font: inherit;
  color: inherit;
  transition: border-color 0.15s;
  :deep(.iconify) {
    color: var(--fm-blue-ink);
  }
  strong {
    display: block;
    margin: 8px 0;
    font-size: 30px;
    line-height: 1.2;
    font-weight: 600;
  }
}
.ops-home .reading:hover,
.ops-home .reading[aria-pressed='true'] {
  border-color: var(--el-color-primary);
}
.reading:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}
.bar {
  display: block;
  overflow: hidden;
  height: 5px;
  margin: 10px 0;
  border-radius: 6px;
  background: var(--el-fill-color-darker);
}
.bar i {
  display: block;
  height: 100%;
  border-radius: 6px;
  background: var(--fm-blue-ink);
}
.disk {
  margin: 18px 0;
}
@media (max-width: 1120px) {
  .cards {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .overview-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
@media (max-width: 620px) {
  .cards,
  .overview-grid {
    gap: 10px;
  }
  .ops-home :deep(.panel) {
    padding: 14px;
  }
  .ops-home :deep(dl) {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .reading strong {
    font-size: 24px;
  }
  .reading .muted {
    font-size: 12px;
  }
  .reading :deep(.iconify) {
    display: none;
  }
  .navigation :deep(.el-tabs__item) {
    padding: 0 10px;
  }
}
</style>
