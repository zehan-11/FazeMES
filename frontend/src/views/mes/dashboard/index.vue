<template>
  <div ref="screen" class="production-screen">
    <header class="screen-header">
      <div class="brand"><img src="/fazemes-logo.svg" alt="FazeMES标识" /><span>FazeMES</span></div>
      <div class="screen-heading"
        ><h1>{{ sim ? '模拟生产 · 独立演示' : '生产实时大屏' }}</h1></div
      >
      <div class="screen-clock"
        ><strong>{{ clock }}</strong
        ><span>{{ dateLabel }}</span></div
      >
    </header>
    <nav class="themes" aria-label="大屏主题">
      <div
        ><button
          v-for="t in themes"
          :key="t.id"
          :aria-pressed="theme === t.id"
          @click="choose(t.id)"
          >{{ t.name }}</button
        ></div
      >
      <div
        ><select v-model.number="period" aria-label="轮播间隔" @change="remaining = period"
          ><option v-for="n in [5, 10, 15, 30, 60]" :key="n" :value="n">{{ n }} 秒</option></select
        >
        <button :aria-pressed="rotating" @click="toggleRotation">{{
          rotating ? '暂停轮播 · ' + remaining + 's' : '▶ 自动轮播'
        }}</button></div
      >
    </nav>
    <div class="screen-controls">
      <div v-if="sim" class="filter-controls simulation">
        <strong
          >{{
            status !== 'OPEN' ? '等待重连' : stalled ? '等待响应' : paused ? '已暂停' : '模拟运行中'
          }}
          · {{ tick }} / {{ cycleLength }}</strong
        >
        <button class="period-switch" @click="paused = !paused">{{
          paused ? '继续' : '暂停'
        }}</button>
        <button
          v-for="s in [1, 5, 10]"
          :key="s"
          class="period-switch"
          :aria-pressed="speed === s"
          @click="speed = s"
          >{{ s }}×</button
        >
        <button class="period-switch" @click="startShift">复位</button>
        <button class="period-switch" @click="stopShift">退出模拟</button>
        <button class="period-switch" :aria-pressed="panel" @click="togglePanel">异常控制</button>
        <span>虚拟产线 · 不写入业务库</span>
      </div>
      <div v-else class="filter-controls">
        <el-select
          v-model="filters.workshopId"
          placeholder="全部车间"
          aria-label="车间"
          clearable
          popper-class="production-screen-popper"
          :teleported="false"
          @change="changeWorkshop"
        >
          <el-option
            v-for="w in data?.workshops || []"
            :key="w.id"
            :label="$catalogLabel(w.name)"
            :value="w.id"
          />
        </el-select>
        <el-select
          v-model="filters.workstationId"
          placeholder="全部工作站"
          aria-label="工作站"
          clearable
          popper-class="production-screen-popper"
          :teleported="false"
          @change="load"
        >
          <el-option
            v-for="w in workstationOptions"
            :key="w.id"
            :label="`${$catalogLabel(w.name)} · ${w.scheduleLabel}`"
            :value="w.id"
          />
        </el-select>
        <el-date-picker
          v-model="filters.date"
          type="date"
          aria-label="生产日期"
          value-format="YYYY-MM-DD"
          :clearable="false"
          :shortcuts="dateShortcuts"
          popper-class="production-screen-popper"
          :teleported="false"
          @change="load"
        />
      </div>
      <div class="refresh-controls"
        ><template v-if="!sim">
          <button class="period-switch launch" :disabled="!live || !!error" @click="startShift"
            >▶ 模拟生产</button
          >
          <span
            :class="['live-state', { failed: error, offline: !autoRefresh || status !== 'OPEN' }]"
            :title="productionContext"
            role="status"
            >{{
              error
                ? '刷新失败'
                : !autoRefresh
                  ? '已暂停'
                  : status === 'OPEN'
                    ? '实时联动'
                    : '30秒轮询'
            }}</span
          >
          <el-switch v-model="autoRefresh" active-text="自动更新" aria-label="自动刷新" />
          <el-button :loading="loading" @click="load">刷新</el-button> </template
        ><el-button @click="toggleFullscreen">全屏</el-button>
        <HistoryBackButton with-label />
      </div>
    </div>
    <div v-if="sim && panel" class="manual">
      <select v-model.number="line" aria-label="选择模拟产线"
        ><option v-for="(m, i) in sim.machines" :key="m.id" :value="i"
          >{{ m.name }} · {{ deviceStatus(m.status) }}</option
        ></select
      >
      <button v-for="reason in incidents" :key="reason" @click="trigger(reason)">{{
        reason.split(' · ')[0]
      }}</button>
      <button @click="expedite" :disabled="sim.workOrders[line].name.startsWith('加急')"
        >加急追加 60 件</button
      >
      <button @click="trigger('')">恢复本线</button>
      <button @click="restoreAll">全部恢复</button>
      <span role="status">{{ message || '手动停线需主动恢复' }}</span></div
    >
    <div v-if="error && !sim" class="screen-error" role="alert"
      >{{ error }}{{ data ? ` · 保留上次成功数据 ${formatDate(data.updatedAt)}` : '' }}</div
    >
    <main v-if="data && theme === 'factory'" class="factory-view">
      <WorkshopTwin
        v-if="active"
        :machines="data.machines || []"
        :alarms="alarmStations"
        :tasks="data.tasks"
        :focus="focusId"
        :paused="!!sim && (paused || stalled || status !== 'OPEN')"
        @station="openStation"
      />
      <div class="strip"
        ><span
          >车间设备 <b>{{ deviceCount }}</b></span
        ><span
          >生产中 <b>{{ running }}</b></span
        ><span
          >完成产量 <b>{{ format(data.produced) }}</b></span
        ><span :class="{ red: data.activeAndon }">{{ warning }}</span></div
      >
    </main>
    <OperationsBoard
      v-else-if="data && theme !== 'overview' && theme !== 'factory'"
      :mode="theme"
      :data="data"
    />
    <main v-else-if="data" class="screen-main">
      <div class="analytics-column">
        <section class="screen-panel production-panel" :title="productionContext">
          <div class="panel-heading"><h2>生产运行概况</h2></div>
          <div class="production-metrics">
            <article
              v-for="(k, index) in kpis.slice(0, 3)"
              :key="k.label"
              class="metric-row"
              :class="k.tone"
            >
              <span class="metric-symbol" aria-hidden="true">{{ ['产', '成', '质'][index] }}</span>
              <span>{{ k.label }}</span
              ><strong>{{ k.value }}</strong>
            </article>
          </div>
          <div class="production-counts"
            ><span
              >任务 <b>{{ data.taskCount }}</b></span
            ><span
              >报工 <b>{{ data.feedbackCount }}</b></span
            ><span
              >合格 <b>{{ format(data.qualified) }}</b></span
            ></div
          >
        </section>
        <section class="screen-panel trend-panel">
          <div class="panel-heading">
            <h2>{{ hourly ? '分时产量' : '近7日产量趋势' }}</h2>
            <button
              v-if="data.hourly"
              class="period-switch"
              type="button"
              @click="hourly = !hourly"
            >
              {{ hourly ? '查看近7日' : '查看分时' }}
            </button>
          </div>
          <div
            class="chart-body"
            :title="(hourly ? data.hourly : data.trend)?.length ? '' : '所选时段无已完成报工。'"
            ><Echart :options="trendOptions" height="100%"
          /></div>
        </section>
        <section class="screen-panel ranking-panel">
          <div class="panel-heading"
            ><h2>城市排行</h2><span v-if="mapExample" class="example-badge">静态参考</span></div
          >
          <ChinaDistributionMap
            :cities="mapCities"
            :metric-label="mapExample ? '市场参考' : '当日关联工单数'"
            :unit="mapExample ? '参考值' : '单'"
            :is-example="mapExample"
            view="ranking"
          />
        </section>
      </div>
      <div class="production-column">
        <section
          class="screen-panel map-panel"
          :title="mapExample ? '静态市场参考资料' : regionData?.basis"
        >
          <div class="panel-heading">
            <div class="tabs">
              <button class="period-switch" :aria-pressed="twin" @click="twin = true"
                >3D 车间</button
              >
              <button class="period-switch" :aria-pressed="!twin" @click="twin = false">{{
                mapExample ? '市场参考' : '客户工单地图'
              }}</button>
            </div>
            <small v-if="twin"
              >设备 {{ data.machines?.length || 0 }} / {{ deviceCount }} · 每页 12 台</small
            >
            <div v-else class="map-controls"
              ><span v-if="!mapExample" class="map-count"
                >已定位
                <b
                  >{{ regionData?.locatedOrderCount || 0 }}/{{
                    regionData?.totalOrderCount || 0
                  }}</b
                >
                · 待定位 <b>{{ regionData?.unlocatedOrderCount || 0 }}</b></span
              ><el-switch
                v-if="!sim"
                v-model="mapExample"
                active-text="参考分布"
                aria-label="切换市场参考分布"
            /></div>
          </div>
          <WorkshopTwin
            v-if="twin && active"
            :machines="data.machines || []"
            :alarms="alarmStations"
            :tasks="data.tasks"
            :focus="focusId"
            :paused="!!sim && (paused || stalled || status !== 'OPEN')"
            @station="openStation"
          />
          <ChinaDistributionMap
            v-else-if="!twin"
            :cities="mapCities"
            :metric-label="mapExample ? '市场参考' : '当日关联工单数'"
            :unit="mapExample ? '参考值' : '单'"
            :is-example="mapExample"
            view="map"
            :empty-text="
              regionData?.totalOrderCount
                ? '已有工单，需完善客户的标准城市地址。'
                : '所选日期及范围暂无关联工单，可调整日期或筛选。'
            "
          />
        </section>
        <section class="screen-panel flow-panel">
          <div class="panel-heading"><h2>工位生产动态</h2></div>
          <div v-if="!stationTasks.length" class="screen-empty"
            >当前范围尚未建立工位，请先完善工作站资料。</div
          >
          <div v-else class="flow-strip">
            <template v-for="(station, index) in flowStations" :key="station.id">
              <button class="topology-station" @click="openStation(station.id)"
                ><span class="station-node" aria-hidden="true"><Icon icon="ep:setting" /></span
                ><span
                  ><strong>{{ $catalogLabel(station.name) }}</strong
                  ><small>{{
                    station.count
                      ? `${format(station.produced)} / ${format(station.target)}`
                      : '所选日期未排产'
                  }}</small></span
                ></button
              >
              <div
                v-if="index < flowStations.length - 1"
                class="topology-link"
                aria-hidden="true"
              ></div>
            </template>
          </div>
        </section>
        <section class="screen-panel orders-panel">
          <div class="panel-heading"
            ><h2>工单执行进度</h2><span class="panel-total">{{ data.workOrders.length }}</span></div
          >
          <div class="panel-scroll" tabindex="0" aria-label="工单执行进度列表">
            <div v-if="!data.workOrders.length" class="screen-empty"
              >所选日期没有关联排产工单，可调整日期或车间查看。</div
            >
            <table v-else class="order-table">
              <thead
                ><tr><th>工单编码</th><th>工单名称</th><th>已产 / 目标</th><th>进度</th></tr></thead
              >
              <tbody
                ><tr v-for="w in data.workOrders" :key="w.id"
                  ><td>{{ w.code }}</td
                  ><td :title="$catalogLabel(w.name)">{{ $catalogLabel(w.name) }}</td
                  ><td>{{ format(w.producedQuantity) }} / {{ format(w.quantity) }}</td
                  ><td
                    ><el-progress
                      :percentage="progress(w.producedQuantity, w.quantity)"
                      :stroke-width="5"
                      color="#32cddd" /></td></tr
              ></tbody>
            </table>
          </div>
        </section>
      </div>
      <div class="operations-column">
        <section class="screen-panel equipment-panel">
          <div class="panel-heading"
            ><h2>设备状态</h2><span class="panel-total">{{ deviceCount }}</span></div
          >
          <div class="device-chart chart-body"
            ><Echart v-if="deviceCount" :options="deviceOptions" height="100%" /><div
              v-if="deviceCount"
              class="device-total"
              ><strong>{{ deviceCount }}</strong
              ><span>设备总数</span></div
            ><div v-else class="screen-empty">{{
              filters.workstationId
                ? '该工位尚未绑定设备，请完善工位设备资源。'
                : '当前车间范围尚无设备台账，请完善设备所属车间。'
            }}</div></div
          >
          <div class="device-legend"
            ><span v-for="d in data.devices" :key="d.status"
              ><i :class="`device-status-${d.status}`"></i>{{ deviceStatus(d.status) }}
              <b>{{ d.count }}</b></span
            ></div
          >
        </section>
        <section class="screen-panel andon-panel">
          <div class="panel-heading"
            ><h2>实时异常预警</h2
            ><button class="period-switch" @click="feed = true">查看事件</button></div
          >
          <div
            :class="['andon-state', { alert: data.activeAndon > 0 }]"
            role="status"
            :title="warning"
            ><i></i>{{ warning }}</div
          >
          <div class="exception-metrics"
            ><article v-for="k in kpis.slice(3)" :key="k.label" :class="['exception-ring', k.tone]"
              ><span>{{ k.label }}</span
              ><strong>{{ k.value }}</strong></article
            ></div
          >
        </section>
        <section v-if="feed" class="screen-panel tasks-panel">
          <div class="panel-heading"
            ><h2>现场事件流</h2
            ><button class="period-switch" @click="feed = false">工位任务</button></div
          >
          <div class="panel-scroll events" tabindex="0">
            <div v-if="!events.length" class="screen-empty">暂无报工或异常</div>
            <button
              v-for="event in events"
              :key="event.key"
              :class="{ danger: event.danger }"
              :disabled="!event.station"
              @click="event.station && openStation(event.station)"
            >
              <time>{{ event.time }}</time
              ><span>{{ event.text }}</span></button
            >
          </div></section
        >
        <section v-else class="screen-panel tasks-panel">
          <div class="panel-heading"
            ><button class="period-switch" @click="feed = true">← 事件流</button><h2>工位任务</h2
            ><span
              class="panel-total"
              :title="`${activeStationCount} 个已排产 / ${stationTasks.length} 个工位 · 展示前8项`"
              >{{ stationTasks.length }}</span
            ></div
          >
          <div class="panel-scroll" tabindex="0" aria-label="工位任务列表">
            <div v-if="!stationTasks.length" class="screen-empty"
              >当前范围尚未建立工位，请先完善工作站资料。</div
            >
            <button
              v-for="s in visibleStationTasks"
              :key="s.id"
              class="station-row"
              @click="openStation(s.id)"
              ><div
                ><strong>{{ $catalogLabel(s.name) }}</strong
                ><span>{{
                  s.count ? `${s.count} 项任务` : '工位已建档 · 所选日期未排产'
                }}</span></div
              ><el-progress
                :percentage="progress(s.produced, s.target)"
                :stroke-width="5"
                color="#32cddd"
              /><div class="station-quantity"
                ><span>{{ format(s.produced) }} / {{ format(s.target) }}</span
                ><span>查看 →</span></div
              ></button
            >
          </div>
        </section>
      </div>
    </main>
    <GlassSkeleton v-else-if="loading" variant="dashboard" label="正在读取生产业务数据" />
    <div v-else class="screen-empty">数据尚未加载，请点击刷新重试。</div>
    <el-drawer
      v-model="drawer"
      :title="`${$catalogLabel(selectedStationName)} · ${data?.date || filters.date} 任务`"
      size="min(900px, 90vw)"
      class="production-screen-drawer"
      :append-to="screen"
      append-to-body
    >
      <el-table :data="selectedTasks" empty-text="暂无任务"
        ><el-table-column prop="code" label="任务编码" min-width="150" /><el-table-column
          prop="name"
          label="任务名称"
          min-width="140" /><el-table-column prop="quantity" label="目标" /><el-table-column
          prop="producedQuantity"
          label="已产" /><el-table-column label="状态"
          ><template #default="{ row }">{{ orderStatus(row.status) }}</template></el-table-column
        ><el-table-column prop="startTime" label="计划开始" min-width="165"
      /></el-table>
      <el-button v-if="!sim" class="mt-16px" type="primary" @click="enterWorkbench"
        >进入工位工作台</el-button
      >
    </el-drawer>
  </div>
</template>

<script setup lang="ts">
import HistoryBackButton from '@/components/HistoryBackButton.vue'
import GlassSkeleton from '@/components/GlassSkeleton.vue'
import { formatQuantity, quantityText, quantityUnits } from '@/utils/mesQuantity'
import { formatDate } from '@/utils/formatTime'
import dayjs from 'dayjs'
import OperationsBoard from './components/OperationsBoard.vue'
import {
  advance,
  cycleLength,
  newShift,
  incidents,
  intervene,
  rushOrder,
  type SimulationEvent
} from './simulation'
import { defineAsyncComponent } from 'vue'
const WorkshopTwin = defineAsyncComponent(() => import('./components/WorkshopTwin.vue'))
import { useWebSocket, useThrottleFn, useEventListener } from '@vueuse/core'
import { getAccessToken } from '@/utils/auth'
import { Echart } from '@/components/Echart'
import type { EChartsOption } from 'echarts'
import { DashboardApi, type ProductionDashboard } from '@/api/mes/dashboard'
import ChinaDistributionMap from './components/ChinaDistributionMap.vue'
import { YUNSHU_EXAMPLE_CITIES } from './components/chinaDistribution'
defineOptions({ name: 'MesProductionDashboard' })
const router = useRouter()
const screen = ref<HTMLElement>()
const live = ref<ProductionDashboard>()
const sim = ref<ProductionDashboard>()
const data = computed(() => sim.value || live.value)
const themes = [
  { id: 'overview', name: '生产指挥' },
  { id: 'factory', name: '数字孪生' },
  { id: 'quality', name: '质量监控' },
  { id: 'warehouse', name: '仓储物流' },
  { id: 'equipment', name: '设备监控' },
  { id: 'decision', name: '决策分析' }
] as const
type Theme = (typeof themes)[number]['id']
const theme = ref<Theme>('overview')
const rotating = ref(false)
const period = ref(15)
const remaining = ref(15)
const panel = ref(false)
const line = ref(0)
const message = ref('')
const focusId = ref<number>()
const running = computed(() => data.value?.devices.find((d) => d.status === 2)?.count || 0)
const twin = ref(true)
function choose(id: Theme) {
  theme.value = id
  remaining.value = period.value
  focusId.value = undefined
}
function toggleRotation() {
  rotating.value = !rotating.value
  remaining.value = period.value
}
function togglePanel() {
  panel.value = !panel.value
  remaining.value = period.value
}
function rotate() {
  if (!rotating.value || !active.value || document.hidden || drawer.value || !data.value) return
  if (--remaining.value <= 0)
    choose(themes[(themes.findIndex((t) => t.id === theme.value) + 1) % themes.length].id)
}
function trigger(reason: string) {
  const d = sim.value
  if (!d) return
  intervene(d, line.value, reason)
  message.value = d.machines[line.value].name + ' · ' + (reason || '已恢复')
  remaining.value = period.value
  focusId.value = undefined
  if (reason) {
    if (theme.value === 'overview') twin.value = true
    nextTick(() => {
      focusId.value = d.machines[line.value].id
    })
  }
}
function restoreAll() {
  const d = sim.value
  if (!d) return
  d.machines.forEach((_, i) => intervene(d, i, ''))
  message.value = '全部产线已恢复'
  focusId.value = undefined
}
function expedite() {
  const d = sim.value
  if (!d) return
  rushOrder(d, line.value)
  message.value = d.machines[line.value].name + ' · 目标增加 60 件'
}
watch(line, () => {
  message.value = ''
})
const feed = ref(true)
const paused = ref(false)
const speed = ref(1)
const tick = ref(0)
const stalled = ref(false)
let run = 0
let previousTwin = true
let lastSent = 0
function startShift() {
  if (!sim.value) {
    previousTwin = twin.value
    panel.value = true
  }
  message.value = ''
  focusId.value = undefined
  remaining.value = period.value
  run++
  tick.value = 0
  lastSent = 0
  stalled.value = false
  sim.value = newShift()
  paused.value = false
  twin.value = true
  drawer.value = false
  feed.value = true
  mapExample.value = false
}
function stopShift() {
  run++
  drawer.value = false
  focusId.value = undefined
  sim.value = undefined
  twin.value = previousTwin
  load()
}
const alarmStations = computed(() => (data.value?.alerts || []).map((a) => a.stationId))
// Focus a newly raised business alert once. Repeated refreshes should leave the camera alone.
watch(
  () => live.value?.alerts,
  (alerts, previous) => {
    const alert = alerts?.[0]
    if (!sim.value && active.value && previous?.[0]?.id !== alert?.id && previous && alert) {
      focusId.value = alert.stationId
    }
  }
)
const warning = computed(() => {
  const d = data.value
  if (!d) return ''
  if (d.activeAndon) return d.activeAndon + ' 条安灯 · ' + (d.alerts?.[0]?.reason || '等待处理')
  if (d.shortageWorkOrderCount) return '全厂缺料 · ' + d.shortageWorkOrderCount + ' 张工单'
  if (d.pendingInspection) return '过程待检 · ' + d.pendingInspection + ' 单'
  return '当前无活动安灯或待办'
})
const events = computed(() => {
  const d = data.value
  if (!d) return []
  const station = (id: number) => d.workstations.find((s) => s.id === id)?.name || '现场'
  const at = (time: string) => dayjs(time).format('HH:mm:ss')
  return [
    ...(d.alerts || []).map((a) => ({
      key: 'a' + a.id,
      station: a.stationId,
      time: at(a.raisedAt),
      text: station(a.stationId) + ' · ' + (a.reason || '活动安灯'),
      danger: true
    })),
    ...(d.recent || []).map((f) => ({
      key: 'f' + f.id,
      station: f.stationId,
      time: at(f.reportedAt),
      text:
        station(f.stationId) +
        ' · 报工 +' +
        format(f.produced) +
        (Number(f.rejected) ? ' / 不合格 ' + format(f.rejected) : ''),
      danger: false
    }))
  ]
})
const mapExample = ref(false)
const regionData = computed(() => data.value?.regionalDistribution)
const mapCities = computed(() =>
  mapExample.value ? YUNSHU_EXAMPLE_CITIES : regionData.value?.cities || []
)
const loading = ref(false)
const error = ref('')
const autoRefresh = ref(true)
const filters = reactive<{ workshopId?: number; workstationId?: number; date: string }>({
  date: dayjs().format('YYYY-MM-DD')
})
const now = ref(new Date())
const clock = computed(() => dayjs(now.value).format('HH:mm:ss'))
const dateLabel = computed(() => dayjs(now.value).format('YYYY年MM月DD日'))
const today = computed(() => dayjs(now.value).format('YYYY-MM-DD'))
const hasProduction = computed(() => Boolean(data.value?.taskCount || data.value?.feedbackCount))
const latestActivityDate = computed(() => data.value?.availability?.latestActivityDate)
const workstationOptions = computed(() => {
  const scheduled = new Set(data.value?.tasks.map((task) => task.workstationId))
  const completeList = (data.value?.taskCount || 0) <= (data.value?.tasks.length || 0)
  return (data.value?.workstations || [])
    .map((station) => ({
      ...station,
      scheduled: scheduled.has(station.id),
      scheduleLabel: scheduled.has(station.id)
        ? '有排产'
        : completeList && (!filters.workstationId || filters.workstationId === station.id)
          ? '未排产'
          : '待查看'
    }))
    .sort((left, right) => Number(right.scheduled) - Number(left.scheduled))
})
// Keep the remote layout: date actions live in the existing picker's popover.
const dateShortcuts = computed(() => [
  { text: '今天', value: () => dayjs(today.value).toDate() },
  ...(latestActivityDate.value && latestActivityDate.value !== today.value
    ? [
        {
          text: `最近有数据日期 ${latestActivityDate.value}`,
          value: () => dayjs(latestActivityDate.value).toDate()
        }
      ]
    : [])
])
const productionContext = computed(() => {
  if (!data.value) return '正在读取生产业务数据'
  const date = data.value.date
  const period =
    date === today.value ? '当日生产' : date > today.value ? '计划日期' : '历史生产数据'
  const activity = hasProduction.value
    ? `${data.value.taskCount} 项任务 · ${data.value.feedbackCount} 笔完成报工`
    : '所选范围当日暂无排产和已完成报工；可从日期选择器查看最近有数据日期'
  return `${date} · ${period} · ${activity}。${data.value.basis}`
})
const format = (n: unknown) => formatQuantity(n ?? '0')
const progress = (produced: number | string, target: number | string) =>
  Number(target) > 0
    ? Math.min(100, Math.max(0, Math.round((Number(produced || 0) / Number(target)) * 100)))
    : 0
const ratio = computed(() =>
  Number(data.value?.produced) > 0
    ? `${((Number(data.value?.qualified) / Number(data.value?.produced)) * 100).toFixed(2)}%`
    : '—'
)
const kpis = computed(() => [
  {
    label: '工序任务目标',
    value: format(data.value?.target),
    tone: ''
  },
  {
    label: '完成报工产量',
    value: format(data.value?.produced),
    tone: 'teal'
  },
  {
    label: '报工合格率',
    value: ratio.value,
    tone: 'teal'
  },
  {
    label: '过程待检单',
    value: format(data.value?.pendingInspection),
    tone: 'amber'
  },
  {
    label: '活动安灯',
    value: format(data.value?.activeAndon),
    tone: 'rose'
  },
  {
    label: '全厂缺料工单',
    value: data.value?.shortageAvailable ? format(data.value.shortageWorkOrderCount) : '—',
    tone: 'amber'
  }
])
let requestSequence = 0
async function load() {
  const sequence = ++requestSequence
  loading.value = true
  error.value = ''
  try {
    const result = await DashboardApi.production({ ...filters })
    if (sequence === requestSequence) live.value = result
  } catch {
    if (sequence === requestSequence) error.value = '生产数据刷新失败，请检查网络或服务后重试。'
  } finally {
    if (sequence === requestSequence) loading.value = false
  }
}
const changeWorkshop = () => {
  filters.workstationId = undefined
  load()
}
const deviceLabels: Record<number, string> = { 1: '停机', 2: '生产中', 3: '维护中' }
const deviceColors: Record<number, string> = { 1: '#74849b', 2: '#35d5c0', 3: '#f3b85f' }
const orderLabels: Record<number, string> = {
  0: '草稿',
  1: '已确认',
  2: '审批中',
  3: '已审批',
  4: '已完成',
  5: '已取消'
}
const deviceStatus = (s: number) => deviceLabels[s] || `状态 ${s}`
const orderStatus = (s: number) => orderLabels[s] || String(s)
const deviceCount = computed(
  () => data.value?.devices.reduce((s, d) => s + Number(d.count), 0) || 0
)
const deviceOptions = computed<EChartsOption>(() => ({
  backgroundColor: 'transparent',
  color: ['#74849b', '#35d5c0', '#f3b85f'],
  tooltip: { trigger: 'item' },
  series: [
    {
      type: 'pie',
      radius: ['61%', '82%'],
      label: { show: false },
      itemStyle: { borderColor: '#050e16', borderWidth: 3 },
      data:
        data.value?.devices.map((d) => ({
          name: deviceStatus(d.status),
          value: Number(d.count),
          itemStyle: { color: deviceColors[d.status] || '#74849b' }
        })) || []
    }
  ]
}))
const hourly = ref(false)
const currentHour = computed(() => now.value.getHours())
const trendOptions = computed<EChartsOption>(() => {
  const hours = Array.from({ length: 24 }, (_, i) => String(i).padStart(2, '0') + ':00')
  const days = Array.from({ length: 7 }, (_, i) =>
    dayjs(data.value?.date || filters.date)
      .subtract(6 - i, 'day')
      .format('YYYY-MM-DD')
  )
  return {
    backgroundColor: 'transparent',
    color: ['#32cddd', '#40e0b5'],
    tooltip: { trigger: 'axis' },
    legend: { top: 0, textStyle: { color: '#a5bbd4' } },
    grid: { left: 12, right: 12, top: 36, bottom: 8, containLabel: true },
    xAxis: {
      type: 'category',
      data: hourly.value ? hours : days.map((d) => d.slice(5)),
      axisLabel: { color: '#91a9c3' },
      axisLine: { lineStyle: { color: '#2a405b' } }
    },
    yAxis: {
      type: 'value',
      axisLabel: { color: '#91a9c3' },
      splitLine: { lineStyle: { color: '#1b3049' } }
    },
    series: (['produced', 'qualified'] as const).map((key, index) => ({
      name: index ? '合格数量' : '报工数量',
      type: 'line',
      smooth: true,
      areaStyle: { opacity: 0.08 },
      data: hourly.value
        ? hours.map((_, hour) => {
            if (data.value?.date === today.value && hour > currentHour.value) return '-'
            return Number(
              data.value?.hourly?.find((row) => Number(row.hourOfDay) === hour)?.[key] || 0
            )
          })
        : days.map((day) =>
            Number(data.value?.trend.find((t) => String(t.day).slice(0, 10) === day)?.[key] || 0)
          )
    }))
  }
})
const stationTasks = computed(() => {
  const result = new Map<
    number,
    { id: number; name: string; count: number; producedUnits: bigint; targetUnits: bigint }
  >()
  data.value?.workstations
    .filter((station) => !filters.workstationId || station.id === filters.workstationId)
    .forEach((station) => {
      result.set(station.id, {
        id: station.id,
        name: station.name,
        count: 0,
        producedUnits: 0n,
        targetUnits: 0n
      })
    })
  data.value?.tasks.forEach((t) => {
    const s = result.get(t.workstationId) || {
      id: t.workstationId,
      name:
        data.value?.workstations.find((s) => s.id === t.workstationId)?.name ||
        `工位 ${t.workstationId}`,
      count: 0,
      producedUnits: 0n,
      targetUnits: 0n
    }
    s.count++
    s.producedUnits += quantityUnits(t.producedQuantity ?? '0') ?? 0n
    s.targetUnits += quantityUnits(t.quantity ?? '0') ?? 0n
    result.set(t.workstationId, s)
  })
  return [...result.values()]
    .sort((left, right) => right.count - left.count || left.id - right.id)
    .map((station) => ({
      ...station,
      produced: quantityText(station.producedUnits),
      target: quantityText(station.targetUnits)
    }))
})
const activeStationCount = computed(
  () => stationTasks.value.filter((station) => station.count > 0).length
)
const flowStations = computed(() => stationTasks.value.slice(0, 5))
const visibleStationTasks = computed(() => stationTasks.value.slice(0, 8))
const drawer = ref(false)
const selectedStation = ref<number>()
const selectedStationName = computed(
  () => data.value?.workstations.find((s) => s.id === selectedStation.value)?.name || '工位'
)
const selectedTasks = computed(
  () => data.value?.tasks.filter((t) => t.workstationId === selectedStation.value) || []
)
const openStation = (id: number) => {
  selectedStation.value = id
  drawer.value = true
}
const enterWorkbench = () => {
  router.push({ path: '/mes/workbench', query: { workstationId: selectedStation.value } })
}
async function toggleFullscreen() {
  try {
    if (document.fullscreenElement) await document.exitFullscreen()
    else await screen.value?.requestFullscreen()
  } catch {
    error.value = '浏览器未允许全屏，可继续使用当前大屏视图。'
  }
}
let clockTimer: ReturnType<typeof setInterval>
const active = ref(false)

let pending = false
function refreshWhenReady() {
  if (sim.value || !active.value || !autoRefresh.value || document.hidden) return
  if (loading.value) pending = true
  else load()
}
const scheduleRefresh = useThrottleFn(refreshWhenReady, 1200, true, true)
watch(loading, (busy) => {
  if (!busy && pending) {
    pending = false
    scheduleRefresh()
  }
})
const { status, open, close, send } = useWebSocket(
  () => {
    const url = new URL('/infra/ws', import.meta.env.VITE_BASE_URL || location.origin)
    url.protocol = url.protocol === 'https:' ? 'wss:' : 'ws:'
    url.searchParams.set('token', getAccessToken())
    return url.href
  },
  {
    immediate: false,
    autoConnect: false,
    autoReconnect: { retries: -1, delay: 5000 },
    heartbeat: { message: 'ping', responseMessage: 'pong', interval: 20000, pongTimeout: 10000 },
    onConnected: () => scheduleRefresh(),
    onMessage: (_, event) => {
      try {
        const frame = JSON.parse(event.data)
        if (frame.type === 'mes-dashboard-changed' && !sim.value) scheduleRefresh()
        if (
          frame.type === 'mes-simulation-event' &&
          sim.value &&
          !paused.value &&
          active.value &&
          !document.hidden
        ) {
          const e: SimulationEvent = JSON.parse(frame.content)
          if (e.run !== run || e.tick !== tick.value) return
          advance(sim.value, e)
          stalled.value = false
          tick.value++
          if (tick.value === cycleLength) paused.value = true
        }
      } catch {
        // The shared channel can also carry plain-text frames.
      }
    }
  }
)
const socketEnabled = computed(() => autoRefresh.value || !!sim.value)
watch([active, socketEnabled], ([visible, automatic]) => {
  if (visible && automatic) {
    open()
    if (!loading.value) scheduleRefresh()
  } else close()
})
useEventListener(document, 'visibilitychange', refreshWhenReady)
onActivated(() => {
  active.value = true
})
onDeactivated(() => {
  active.value = false
  paused.value = true
})
let refreshTimer: ReturnType<typeof setInterval>
let simulator: ReturnType<typeof setInterval>
function step() {
  if (!sim.value || !active.value || paused.value || document.hidden || status.value !== 'OPEN')
    return
  if (tick.value === cycleLength || sim.value.date !== today.value) startShift()
  const time = Date.now()
  if (time - lastSent < 3000 / speed.value) return
  lastSent = time
  send(
    JSON.stringify({
      type: 'mes-simulation-step',
      content: JSON.stringify({ run, tick: tick.value })
    }),
    false
  )
}
watch(tick, () => {
  stalled.value = false
})
let waitSince = 0
let observedTick = -1

onMounted(() => {
  load()
  active.value = true
  simulator = setInterval(() => {
    if (
      !sim.value ||
      paused.value ||
      document.hidden ||
      status.value !== 'OPEN' ||
      observedTick !== tick.value
    ) {
      observedTick = tick.value
      waitSince = Date.now()
      stalled.value = false
    } else if (Date.now() - waitSince > 7000) stalled.value = true
    step()
  }, 100)
  clockTimer = setInterval(() => {
    rotate()
    const wasToday = filters.date === today.value
    now.value = new Date()
    if (wasToday && filters.date !== today.value) {
      filters.date = today.value
      if (!sim.value) load()
    }
  }, 1000)
  refreshTimer = setInterval(() => {
    if (!loading.value) refreshWhenReady()
  }, 30000)
})
onBeforeUnmount(() => {
  active.value = false
  clearInterval(simulator)
  clearInterval(clockTimer)
  clearInterval(refreshTimer)
})
</script>

<style scoped lang="scss">
.production-screen {
  --screen-cyan: #47d9f5;
  --screen-muted: #83a9bc;
  --screen-line: #173744;
  --el-color-primary: #23bcd4;
  --el-text-color-primary: #d8f4ff;
  --el-text-color-regular: #a3c9d9;
  --el-text-color-placeholder: #83a9bc;
  --el-fill-color-blank: #081923;
  --el-border-color: #245064;
  --el-switch-on-color: #148a9a;

  position: fixed;
  z-index: 2000;
  display: flex;
  padding: 10px 18px 14px;
  overflow: auto;
  font-family: 'Microsoft YaHei', 'PingFang SC', sans-serif;
  color: #c6e6ef;
  background:
    radial-gradient(ellipse at 50% -15%, #104263 0%, transparent 56%),
    linear-gradient(150deg, #05101f, #03121c 65%, #050e1c);
  inset: 0;
  flex-direction: column;
  gap: 6px;
  color-scheme: dark;
}

html.dark .production-screen {
  --screen-cyan: var(--fm-blue-ink);
  --screen-muted: var(--fm-secondary);
  --screen-line: var(--fm-line);
  --el-text-color-primary: var(--fm-text);
  --el-text-color-regular: var(--fm-secondary);
  --el-text-color-placeholder: var(--fm-muted);
  --el-fill-color-blank: var(--fm-slot);
  --el-border-color: var(--fm-strong-line);

  color: var(--fm-text);
  background: var(--fm-skylight), var(--fm-curtain);

  .screen-panel {
    background: var(--fm-card-glass);
  }

  .panel-heading,
  .order-table th {
    background: var(--fm-surface);
  }

  .panel-heading {
    border-left-color: var(--fm-tile-hover-line);
  }

  .panel-heading h2,
  .order-table th {
    color: var(--fm-table-label);
  }

  .map-panel .panel-heading {
    background: transparent;
  }

  .order-table td {
    color: var(--fm-text);
    border-color: var(--fm-table-rule);
  }

  .order-table tbody tr:nth-child(even) {
    background: var(--fm-hover);
  }

  .screen-empty,
  .map-count,
  .topology-station {
    color: var(--fm-secondary);
  }

  .station-node,
  :deep(.el-select__wrapper),
  :deep(.el-input__wrapper) {
    background: var(--fm-slot);
  }

  :deep(.el-select__wrapper),
  :deep(.el-input__wrapper) {
    box-shadow: inset 0 0 0 1px var(--fm-strong-line);
  }

  :deep(.el-progress-bar__outer) {
    background: var(--fm-surface);
  }

  :deep(.el-input__inner),
  :deep(.el-progress__text) {
    color: var(--fm-secondary);
  }
}

.themes,
.themes div,
.manual,
.strip {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.themes,
.strip {
  justify-content: space-between;
}

.themes,
.manual {
  flex-shrink: 0;
  padding: 5px 8px;
  background: #0a2032;
  border: 1px solid #23405a;
  border-radius: 9px;
}

.themes button,
.manual button,
.themes select,
.manual select {
  padding: 5px 11px;
  font-size: 13px;
  color: #b4d5eb;
  cursor: pointer;
  background: #0b2437;
  border: 1px solid transparent;
  border-radius: 5px;
}

.themes button:hover,
.manual button:hover,
.themes select,
.manual select {
  border-color: #35647d;
}

.themes button[aria-pressed='true'] {
  color: #81fff1;
  background: #113d4a;
  border-color: #277789;
}

.manual {
  font-size: 12px;
  color: #ffcb85;
  background: #251e1b;
  border-color: #735638;
}

.manual button {
  color: #ffd5a8;
  background: #48312a;
}

.manual button:nth-of-type(n + 5) {
  color: #8ae2ce;
  background: #123b3d;
}

.manual button:disabled {
  cursor: default;
  opacity: 0.45;
}

.factory-view {
  display: flex;
  min-height: 420px;
  overflow: hidden;
  border: 1px solid #23445a;
  border-radius: 12px;
  flex: 1;
  flex-direction: column;
}

.strip {
  padding: 10px 20px;
  font-size: 14px;
  background: #0c2336;
}

.strip b {
  margin-left: 8px;
  font-size: 20px;
  color: #56ebc3;
}

.strip .red {
  color: #ff8d93;
}

@media (height <= 820px) and (width >= 1101px) {
  .production-screen .screen-header {
    min-height: 36px;
  }

  .production-screen .screen-controls {
    padding-bottom: 2px;
  }

  .production-screen .screen-main {
    min-height: 495px;
  }

  .production-screen .production-column {
    grid-template-rows: minmax(245px, 1fr) 76px 125px;
  }

  .production-screen .analytics-column {
    grid-template-rows: auto minmax(130px, 1fr) minmax(125px, 1fr);
  }

  .production-screen .operations-column {
    grid-template-rows: minmax(150px, 1fr) auto minmax(125px, 1fr);
  }
}

.production-screen * {
  box-sizing: border-box;
}

.screen-header {
  flex-shrink: 0;
  display: grid;
  grid-template-columns: 1fr auto 1fr;
  align-items: center;
  min-height: 56px;
  gap: 32px;
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
  font-size: 24px;
  font-weight: 700;
  letter-spacing: 1px;
}

.brand img {
  width: 36px;
  height: 36px;
}

.screen-heading {
  display: flex;
  align-items: center;
  gap: 24px;
}

.screen-heading::before,
.screen-heading::after {
  width: clamp(30px, 8vw, 180px);
  height: 1px;
  background: linear-gradient(90deg, transparent, #238ca4);
  content: '';
}

.screen-heading::after {
  transform: rotate(180deg);
}

.screen-heading h1 {
  margin: 0;
  font-size: clamp(24px, 2vw, 38px);
  font-weight: 700;
  letter-spacing: 6px;
  color: #d9f8ff;
  text-shadow: 0 0 18px #28c5ed85;
  white-space: nowrap;
}

.screen-clock {
  text-align: right;
}

.screen-clock strong {
  display: block;
  font-size: 24px;
  font-variant-numeric: tabular-nums;
}

.screen-clock span {
  font-size: 12px;
  color: var(--screen-muted);
}

.screen-controls,
.filter-controls,
.refresh-controls {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.screen-controls {
  flex-shrink: 0;
  justify-content: space-between;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--screen-line);
}

.filter-controls .el-select {
  width: 146px;
}

.filter-controls :deep(.el-date-editor) {
  width: 146px;
}

.refresh-controls :deep(.el-button + .el-button) {
  margin-left: 0;
}

.refresh-controls :deep(.el-switch__label) {
  color: var(--screen-muted);
}

.production-screen :deep(.el-select__wrapper),
.production-screen :deep(.el-input__wrapper) {
  background: #081923;
  box-shadow: 0 0 0 1px #245064 inset;
}

.production-screen :deep(.el-input__inner) {
  color: #c6e6ef;
}

.live-state {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  margin-right: 6px;
  font-size: 12px;
  color: #41dcb3;
}

.live-state::before {
  width: 6px;
  height: 6px;
  background: currentcolor;
  border-radius: 50%;
  content: '';
  box-shadow: 0 0 8px currentcolor;
}

.live-state.offline {
  color: #f3b85f;
}

.period-switch {
  padding: 3px 8px;
  font-size: 12px;
  color: #7ee0f4;
  cursor: pointer;
  background: #0a2c38;
  border: 1px solid #225264;
  border-radius: 4px;
}

.period-switch:hover {
  color: white;
  border-color: #21c8ee;
}

.live-state.failed {
  color: #ff6485;
}

.screen-error {
  padding: 10px 14px;
  color: #ff9cac;
  background: #311524;
  border: 1px solid #663043;
}

.screen-main {
  display: grid;
  flex: 1;
  min-height: 560px;
  grid-template-columns: minmax(240px, 1fr) minmax(440px, 2.25fr) minmax(250px, 1fr);
  gap: 12px;
}

.analytics-column,
.production-column,
.operations-column {
  display: grid;
  min-width: 0;
  min-height: 0;
  gap: 10px;
}

.analytics-column {
  grid-template-rows: auto minmax(170px, 1fr) minmax(180px, 1fr);
}

.production-column {
  grid-template-rows: minmax(300px, 1fr) 84px 150px;
}

.operations-column {
  grid-template-rows: minmax(180px, 1fr) auto minmax(150px, 1fr);
}

.screen-panel {
  display: flex;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background: linear-gradient(130deg, #0c2438de, #071625da 70%);
  border: 1px solid #1c4056;
  border-radius: 10px;
  box-shadow: 0 5px 22px #0002;
  flex-direction: column;
}

.panel-heading {
  display: flex;
  min-height: 38px;
  padding: 0 12px;
  margin-bottom: 10px;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  background: linear-gradient(95deg, #104059b0, transparent);
  border-left: 2px solid #21c8ee;
}

.simulation {
  font-size: 12px;
  color: #ffcb76;
}

.tabs {
  display: flex;
  gap: 5px;
}

.period-switch[aria-pressed='true'],
.launch {
  font-weight: 700;
  color: #031723;
  background: #53dfec;
  border-color: #53dfec;
}

.period-switch[aria-pressed='true']:hover,
.launch:hover {
  color: #062a39;
  background: #94f7ff;
}

.events button {
  display: flex;
  width: 100%;
  padding: 9px 10px;
  font-size: 12px;
  line-height: 1.5;
  color: #bedde8;
  text-align: left;
  cursor: pointer;
  background: none;
  border: 0;
  border-bottom: 1px solid #1a3244;
  align-items: baseline;
  gap: 9px;
}

.events button:hover {
  background: #14394b;
}

.events time {
  font-variant-numeric: tabular-nums;
  color: #72c6df;
}

.events .danger {
  color: #ff9b9b;
  background: #ff526411;
  border-left: 2px solid #ff6980;
}

.events .danger time {
  color: #ff9b9b;
}

.andon-state.alert i {
  animation: beacon 1.7s infinite;
}

@keyframes beacon {
  50% {
    box-shadow: 0 0 0 5px #ff55752b;
  }
}

@media (prefers-reduced-motion: reduce) {
  .andon-state.alert i {
    animation: none;
  }
}

.screen-panel .andon-state {
  padding: 4px 12px 10px;
  overflow-wrap: anywhere;
}

.screen-panel .production-counts,
.screen-panel .production-metrics {
  padding-inline: 10px;
}

.screen-panel .device-legend {
  padding: 0 8px 6px;
}

.panel-heading h2 {
  margin: 0;
  font-size: 15px;
  font-weight: 500;
  color: #7ee0f4;
}

.panel-total {
  font-size: 16px;
  font-variant-numeric: tabular-nums;
  color: #c6f5ff;
}

.production-metrics {
  display: grid;
  gap: 12px;
  padding: 4px 4px 10px;
}

.metric-row {
  display: grid;
  grid-template-columns: 32px 1fr auto;
  align-items: center;
  gap: 10px;
}

.metric-symbol {
  display: grid;
  width: 30px;
  height: 30px;
  font-size: 12px;
  color: #47d9f5;
  border: 1px solid #199aba;
  border-radius: 50%;
  box-shadow: inset 0 0 10px #0e7e9a55;
  place-items: center;
}

.metric-row > span:nth-child(2) {
  font-size: 13px;
  color: var(--screen-muted);
}

.metric-row strong {
  font-size: clamp(22px, 1.7vw, 32px);
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  color: #dcf8ff;
}

.metric-row.teal strong {
  color: #51dfc8;
}

.production-counts {
  display: flex;
  padding: 10px 4px 0;
  font-size: 11px;
  color: var(--screen-muted);
  border-top: 1px solid #102b38;
  gap: 10px;
  justify-content: space-between;
}

.production-counts b {
  margin-left: 4px;
  font-weight: 500;
  color: #d1f2fb;
}

.chart-body {
  position: relative;
  flex: 1;
  min-height: 0;
}

.ranking-panel :deep(.china-distribution) {
  flex: 1;
  min-height: 0;
}

.example-badge {
  font-size: 12px;
  color: #f5bf61;
}

.map-panel {
  padding: 0;
  background: radial-gradient(ellipse at center, #1c293b, #101925 75%);
}

.map-panel .panel-heading {
  padding: 10px 16px 0;
  margin-bottom: 0;
  background: transparent;
  border-left: 0;
}

.map-panel .panel-heading h2 {
  font-size: 14px;
  color: #c3e1eb;
}

.map-controls {
  display: flex;
  align-items: center;
  gap: 12px;
}

.map-count {
  font-size: 11px;
  color: #83a9bc;
}

.map-count b {
  font-weight: 500;
  color: #b2dce9;
}

.map-controls :deep(.el-switch__label) {
  color: #f5bf61;
}

.map-panel :deep(.china-distribution) {
  min-height: 0;
  flex: 1;
}

.flow-panel .panel-heading {
  min-height: 30px;
  margin-bottom: 4px;
}

.flow-strip {
  display: flex;
  flex: 1;
  align-items: center;
  padding: 0 8px;
}

.topology-station {
  display: flex;
  min-width: 0;
  padding: 6px 3px;
  color: #b8dce7;
  cursor: pointer;
  background: transparent;
  border: 0;
  align-items: center;
  gap: 8px;
}

.station-node {
  display: grid;
  width: 28px;
  height: 28px;
  flex-shrink: 0;
  place-items: center;
  color: #47d9f5;
  background: #0c2935;
  border: 1px solid #21617b;
  border-radius: 50%;
}

.topology-station > span:last-child {
  min-width: 0;
}

.topology-station strong,
.topology-station small {
  display: block;
  max-width: 90px;
  overflow: hidden;
  font-size: 11px;
  font-weight: 400;
  text-align: left;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.topology-station small {
  margin-top: 5px;
  color: var(--screen-muted);
}

.topology-link {
  height: 1px;
  min-width: 8px;
  margin: 0 8px;
  background: #21617b;
  flex: 1;
}

.panel-scroll {
  flex: 1;
  min-height: 0;
  overflow: auto;
  scrollbar-width: thin;
  scrollbar-color: #225164 transparent;
}

.order-table {
  width: 100%;
  font-size: 12px;
  border-collapse: collapse;
  table-layout: fixed;
}

.order-table th {
  position: sticky;
  top: 0;
  z-index: 1;
  padding: 8px 10px;
  font-weight: 400;
  color: #49c7e8;
  text-align: left;
  background: #07202d;
}

.order-table td {
  padding: 9px 10px;
  overflow: hidden;
  color: #a3c9d9;
  text-overflow: ellipsis;
  white-space: nowrap;
  border-bottom: 1px solid #14303b;
}

.order-table tbody tr:nth-child(even) {
  background: #06141c;
}

.order-table th:last-child {
  width: 26%;
}

.screen-panel :deep(.el-progress__text) {
  min-width: 34px;
  font-size: 11px !important;
  color: #a3c9d9;
}

.screen-panel :deep(.el-progress-bar__outer) {
  background: #17313f;
}

.screen-empty {
  display: grid;
  height: 100%;
  min-height: 0;
  padding: 16px;
  font-size: 13px;
  color: #6d96aa;
  text-align: center;
  flex: 1;
  place-items: center;
}

.device-total {
  position: absolute;
  display: grid;
  inset: 0;
  place-content: center;
  text-align: center;
  pointer-events: none;
}

.device-total strong {
  font-size: 30px;
  font-weight: 500;
  color: #d6f4ff;
  font-variant-numeric: tabular-nums;
}

.device-total span {
  margin-top: 5px;
  font-size: 11px;
  color: var(--screen-muted);
}

.device-legend {
  display: flex;
  padding: 8px 0;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 12px;
}

.device-legend span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11px;
  color: var(--screen-muted);
}

.device-legend b {
  color: #dcf8ff;
}

.device-legend i {
  width: 6px;
  height: 6px;
  background: #74849b;
  border-radius: 50%;
}

.device-legend .device-status-2 {
  background: #35d5c0;
}

.device-legend .device-status-3 {
  background: #f3b85f;
}

.andon-state {
  display: flex;
  padding: 3px 4px 12px;
  font-size: 12px;
  color: #51dfb7;
  align-items: center;
  gap: 8px;
}

.andon-state i {
  width: 5px;
  height: 5px;
  background: currentcolor;
  border-radius: 50%;
  box-shadow: 0 0 7px currentcolor;
}

.andon-state.alert {
  color: #ff6485;
}

.exception-metrics {
  display: flex;
  justify-content: space-around;
  gap: 8px;
  padding-bottom: 4px;
}

.exception-ring {
  display: flex;
  width: 30%;
  aspect-ratio: 1;
  align-items: center;
  justify-content: center;
  flex-direction: column;
  gap: 8px;
  border: 1px solid currentcolor;
  border-radius: 50%;
}

.exception-ring.amber {
  color: #e9b858;
}

.exception-ring.rose {
  color: #f65b82;
}

.exception-ring span {
  font-size: clamp(9px, 0.68vw, 12px);
}

.exception-ring strong {
  font-size: clamp(21px, 1.8vw, 32px);
  font-weight: 500;
  color: #d6f4ff;
  font-variant-numeric: tabular-nums;
}

.station-row {
  display: grid;
  width: 100%;
  padding: 12px 4px;
  gap: 8px;
  color: #b8dce7;
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-bottom: 1px solid #14303b;
}

.station-row > div {
  display: flex;
  justify-content: space-between;
  gap: 8px;
}

.station-row strong {
  font-size: 12px;
  font-weight: 500;
}

.station-row span {
  font-size: 11px;
  color: var(--screen-muted);
}

.station-row .station-quantity > span:last-child {
  color: #47d9f5;
}

.station-row:hover,
.topology-station:hover {
  background: #0c2632;
}

.production-screen button:focus-visible,
.panel-scroll:focus-visible {
  outline: 2px solid #47d9f5;
  outline-offset: 2px;
}

@media (width >= 1800px) and (height >= 950px) {
  .production-screen {
    padding: 24px 32px;
    gap: 20px;
  }

  .screen-main {
    gap: 24px;
  }

  .production-column {
    grid-template-rows: minmax(400px, 1fr) 96px 180px;
  }

  .panel-heading {
    min-height: 44px;
  }

  .panel-heading h2 {
    font-size: 18px;
  }

  .production-metrics {
    gap: 18px;
    padding: 12px 4px 18px;
  }

  .metric-row > span:nth-child(2),
  .order-table {
    font-size: 14px;
  }
}

@media (width <= 1150px) {
  .screen-main {
    flex: none;
    min-height: 0;
    grid-template-columns: minmax(250px, 1fr) minmax(400px, 1.8fr);
  }

  .analytics-column {
    grid-template-rows: auto 220px 240px;
  }

  .production-column {
    grid-template-rows: minmax(330px, 1fr) 108px 190px;
  }

  .operations-column {
    grid-column: 1 / -1;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    grid-template-rows: 250px;
    padding: 0;
    border-left: 0;
  }

  .screen-heading::before,
  .screen-heading::after {
    display: none;
  }

  .screen-controls {
    row-gap: 12px;
  }
}

@media (width <= 720px) {
  .production-screen {
    padding: 12px;
  }

  .screen-header {
    grid-template-columns: 1fr auto;
    gap: 12px;
  }

  .brand {
    font-size: 20px;
  }

  .screen-heading {
    grid-column: 1 / -1;
    grid-row: 2;
    justify-content: center;
  }

  .screen-heading h1 {
    font-size: 24px;
  }

  .filter-controls {
    width: 100%;
    gap: 6px;
  }

  .filter-controls .el-select,
  .filter-controls :deep(.el-date-editor) {
    width: 0;
    flex: 1;
    min-width: 0;
  }

  .refresh-controls {
    gap: 8px;
  }

  .screen-main {
    display: flex;
    flex-direction: column;
  }

  .production-column {
    order: -1;
    grid-template-rows: 360px auto 240px;
  }

  .analytics-column {
    padding-right: 0;
    border-right: 0;
    grid-template-rows: auto 240px 260px;
  }

  .operations-column {
    display: grid;
    grid-template-columns: 1fr;
    grid-template-rows: 270px auto 260px;
  }

  .map-panel .panel-heading {
    flex-wrap: wrap;
  }

  .map-controls {
    width: 100%;
    justify-content: space-between;
  }

  .flow-strip {
    padding: 10px 4px;
    overflow-x: auto;
  }

  .topology-station {
    flex-shrink: 0;
  }

  .exception-ring {
    width: 28%;
    max-width: 120px;
  }

  .exception-ring span {
    font-size: 12px;
  }

  .exception-ring strong {
    font-size: 28px;
  }

  .order-table {
    min-width: 530px;
  }
}
</style>

<style lang="scss">
.production-screen-popper,
.production-screen-drawer {
  --el-color-primary: #23bcd4;
  --el-bg-color: #091923;
  --el-bg-color-overlay: #091923;
  --el-fill-color-blank: #091923;
  --el-fill-color-light: #12303e;
  --el-text-color-primary: #d8f4ff;
  --el-text-color-regular: #a3c9d9;
  --el-text-color-secondary: #83a9bc;
  --el-border-color: #245064;
  --el-border-color-light: #173744;
  --el-border-color-lighter: #173744;
}

html.dark :is(.production-screen-popper, .production-screen-drawer) {
  --el-bg-color: var(--fm-surface);
  --el-bg-color-overlay: var(--fm-overlay);
  --el-fill-color-blank: var(--fm-surface);
  --el-fill-color-light: var(--fm-raised);
  --el-text-color-primary: var(--fm-text);
  --el-text-color-regular: var(--fm-secondary);
  --el-text-color-secondary: var(--fm-muted);
  --el-border-color: var(--fm-strong-line);
  --el-border-color-light: var(--fm-line);
  --el-border-color-lighter: var(--fm-divider);
}
</style>
