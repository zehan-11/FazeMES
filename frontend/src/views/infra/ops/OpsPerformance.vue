<template>
  <div class="performance">
    <div class="row tools">
      <el-radio-group v-model="range" size="small" aria-label="性能统计范围">
        <el-radio-button value="15m">15 分钟</el-radio-button>
        <el-radio-button value="30m">30 分钟</el-radio-button>
        <el-radio-button value="1h">1 小时</el-radio-button>
        <el-radio-button value="6h">6 小时</el-radio-button>
      </el-radio-group>
      <span class="muted time">{{ view ? clock(view.from) + ' – ' + clock(view.to) : '' }}</span>
      <div class="row">
        <el-switch v-model="automatic" active-text="自动刷新" />
        <el-button :loading="loading" @click="refresh"
          ><Icon icon="ep:refresh" class="mr-6px" />刷新</el-button
        >
        <el-button type="primary" @click="compare = true">优化实测</el-button>
        <el-button v-if="canReport" @click="emit('report', range)">全接口报告</el-button>
      </div>
    </div>
    <el-alert
      v-if="error"
      type="error"
      :closable="false"
      title="性能数据读取失败，请检查服务和权限。"
    />
    <el-alert
      v-else-if="view?.delayed || view?.dropped"
      type="warning"
      :closable="false"
      :title="'统计写入延迟或缺失，本次启动已丢弃 ' + view?.dropped + ' 条。'"
    />
    <el-skeleton v-if="!view && loading" :rows="8" animated />
    <template v-if="view && stats">
      <div class="row scope">
        <h2>{{ selected ? selected.method + ' ' + selected.route : '全部接口' }}</h2>
        <el-button v-if="selected" type="primary" link @click="select()">返回全部接口</el-button>
        <span class="muted"
          >本次启动累计 {{ fmt(view.sinceStart, 0) }} 次 · 慢请求 ≥ {{ view.slowMs }} ms</span
        >
      </div>
      <div class="metrics">
        <section class="panel reading">
          <span>请求总量</span>
          <strong>{{ fmt(stats.requests, 0) }} <small>次</small></strong>
          <span>{{ fmt(stats.qps) }} QPS</span>
        </section>
        <section class="panel reading">
          <span>P95 响应时间</span>
          <strong>{{ duration(stats.p95) }} <small>ms</small></strong>
          <span>均值 {{ duration(stats.avgMs) }} · 最长 {{ duration(stats.maxMs) }} ms</span>
        </section>
        <section class="panel reading">
          <span>错误率</span>
          <strong :class="{ warn: stats.errorRate > 0 }"
            >{{ fmt(stats.errorRate) }} <small>%</small></strong
          >
          <span
            >系统 {{ stats.systemErrors }} · 业务 {{ stats.businessErrors }} · 拒绝
            {{ stats.denied }}</span
          >
        </section>
        <section class="panel reading">
          <span>每请求 SQL</span>
          <strong>{{ duration(stats.sqlPerRequest) }} <small>次</small></strong>
          <span>均耗时 {{ duration(stats.sqlMsPerRequest) }} ms · 异常 {{ stats.sqlErrors }}</span>
        </section>
      </div>
      <div class="charts">
        <section class="panel">
          <div class="row">
            <h2>接口趋势</h2>
            <el-select v-model="metric" aria-label="接口趋势指标" size="small">
              <el-option v-for="(name, key) in metrics" :key="key" :label="name" :value="key" />
            </el-select>
          </div>
          <Echart v-if="stats.requests" :options="apiChart" height="196px" :not-merge="true" />
          <div v-else class="empty">当前时段没有请求</div>
          <div class="row note">
            <span>P50 {{ duration(stats.p50) }} · P99 {{ duration(stats.p99) }} ms</span>
            <span>慢请求 {{ stats.slowRequests }} 次</span>
          </div>
        </section>
        <section class="panel">
          <div class="row">
            <h2>同期资源</h2>
            <el-select v-model="resource" aria-label="资源指标" size="small">
              <el-option v-for="(name, key) in resources" :key="key" :label="name" :value="key" />
            </el-select>
          </div>
          <Echart
            v-if="view.resources.length"
            :options="resourceChart"
            height="196px"
            :not-merge="true"
          />
          <div v-else class="empty">当前时段没有资源采样</div>
          <div class="row note">
            <span>整机与 JVM 采样 · 缺失时断开</span>
            <span>连接峰值 {{ peakConnections }} 个</span>
          </div>
        </section>
      </div>
      <section class="panel ranking">
        <div class="row">
          <h2>慢接口排行</h2>
          <el-input
            v-model="filter"
            clearable
            placeholder="筛选接口路径"
            aria-label="筛选接口路径"
          />
          <el-select v-model="sort" aria-label="排行依据">
            <el-option v-for="(name, key) in sorts" :key="key" :label="name" :value="key" />
          </el-select>
        </div>
        <p class="muted">点击接口查看趋势。SQL 统计来自请求线程，资源曲线反映整个实例。</p>
        <div v-if="!ranked.length" class="muted">没有匹配的接口</div>
        <div v-else>
          <div class="rank-grid titles" aria-hidden="true">
            <span>接口 / 请求量</span><span>P95 延迟</span><span>慢请求</span><span>错误率</span
            ><span>SQL / 请求</span><span>最慢一次</span>
          </div>
          <div
            v-for="(item, i) in paged"
            :key="item.method + item.route"
            class="rank-grid rank"
            :class="{ chosen: item.method === selected?.method && item.route === selected?.route }"
          >
            <button type="button" @click="select(item)">
              <span class="ordinal">{{ i + 1 + (page - 1) * size }}</span>
              <span class="path"
                ><b>{{ item.route }}</b
                ><small>{{ item.method }} · {{ fmt(item.stats.requests, 0) }} 次</small></span
              >
            </button>
            <span class="delay"
              ><small>P95 </small>{{ item.stats.p95 }} ms
              <i :style="{ width: (100 * item.stats.p95) / maxLatency + '%' }"></i
            ></span>
            <span><small>慢请求 </small>{{ item.stats.slowRequests }} 次</span>
            <span :class="{ warn: item.stats.errorRate > 0 }"
              ><small>错误率 </small>{{ fmt(item.stats.errorRate) }}%</span
            >
            <span><small>SQL </small>{{ fmt(item.stats.sqlPerRequest, 1) }} 次</span>
            <el-button
              v-if="canTrace && item.stats.worstTrace"
              type="primary"
              link
              @click="emit('trace', item.stats.worstTrace)"
              >追踪 {{ item.stats.maxMs }} ms</el-button
            >
            <span v-else>{{ item.stats.maxMs }} ms</span>
          </div>
        </div>
        <div class="row footer muted">
          <span
            >共 {{ ranked.length }} 个接口 · 当前范围执行 {{ fmt(stats.sqlCount, 0) }} 次 SQL，累计
            {{ fmt(stats.sqlMs, 1) }} ms</span
          >
          <el-pagination
            v-if="ranked.length > size"
            v-model:current-page="page"
            small
            background
            layout="prev,pager,next"
            :page-size="size"
            :total="ranked.length"
            :pager-count="5"
          />
        </div>
      </section>
    </template>
    <OpsBenchmark v-model="compare" />
  </div>
</template>

<script setup lang="ts">
import { Echart } from '@/components/Echart'
import { getPerformance, type ApiRoute, type PerformanceView } from '@/api/infra/ops'
import type { EChartsOption, LineSeriesOption } from 'echarts'
import { formatDate } from '@/utils/formatTime'
import { useAppStore } from '@/store/modules/app'
import OpsBenchmark from './OpsBenchmark.vue'

const props = defineProps<{
  canTrace: boolean
  canReport: boolean
  initialRoute?: ApiRoute
  initialRange?: string
}>()
const emit = defineEmits<{ trace: [id: string]; report: [range: string] }>()
const app = useAppStore()
const view = shallowRef<PerformanceView>()
const stats = computed(() => view.value?.summary)
const selected = ref<ApiRoute | undefined>(props.initialRoute)
const range = ref(props.initialRange || '15m')
const filter = ref('')
const error = ref(false)
const loading = ref(false)
const automatic = ref(true)
const compare = ref(false)
const page = ref(1)
const size = 8
const metrics = {
  latency: '响应时间',
  requests: '请求量',
  qps: 'QPS',
  errorRate: '错误率',
  sqlPerRequest: '每请求 SQL'
}
const resources = {
  cpu: 'CPU 使用率',
  memory: '内存与堆',
  poolUsage: '连接池使用率',
  gcMillis: 'GC 耗时'
}
const sorts = {
  p95: 'P95 最高',
  maxMs: '最大耗时',
  slowRequests: '慢请求最多',
  requests: '请求最多',
  errorRate: '错误率最高',
  sqlPerRequest: 'SQL 最多'
}
const sort = ref<keyof typeof sorts>('p95')
const metric = ref<keyof typeof metrics>('latency')
const resource = ref<keyof typeof resources>('cpu')
const clock = (t: number) => formatDate(Number(t), 'HH:mm:ss')
const fmt = (value: number, digits = 2) =>
  Number(value).toLocaleString('zh-CN', { maximumFractionDigits: digits })
const duration = (value: number) => (stats.value?.requests ? fmt(value) : '—')
const ranked = computed(() =>
  (view.value?.ranking ?? [])
    .filter((item) =>
      (item.method + ' ' + item.route).toLowerCase().includes(filter.value.trim().toLowerCase())
    )
    .sort((a, b) => b.stats[sort.value] - a.stats[sort.value])
)
const paged = computed(() => ranked.value.slice((page.value - 1) * size, page.value * size))
const maxLatency = computed(() => Math.max(1, ...ranked.value.map((item) => item.stats.p95)))
const peakConnections = computed(() => {
  const list =
    view.value?.resources.flatMap((row) => (row.connections == null ? [] : [row.connections])) ?? []
  return list.length ? Math.max(...list) : '—'
})
watch([filter, sort], () => (page.value = 1))
watch(ranked, () => {
  if ((page.value - 1) * size >= ranked.value.length) page.value = 1
})

type Curve = [string, (number | null)[]]
function chart(series: Curve[], unit: string): EChartsOption {
  const colors = app.getIsDark
    ? ['#83caff', '#5cdebe', '#ffa673']
    : ['#2067c8', '#087e72', '#c05621']
  return {
    animation: false,
    color: colors,
    tooltip: {
      trigger: 'axis',
      confine: true,
      renderMode: 'richText',
      valueFormatter: (v) => (v == null ? '—' : fmt(Number(v)) + unit)
    },
    legend: {
      show: series.length > 1,
      right: 0,
      top: 6,
      icon: 'circle',
      itemWidth: 8,
      itemHeight: 8,
      textStyle: { color: app.getIsDark ? '#b6c8dc' : '#5d7086' }
    },
    grid: { left: 4, right: 16, top: 40, bottom: 4, containLabel: true },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: view.value?.trend.map((pt) => clock(pt.at).slice(0, 5)),
      axisLabel: { hideOverlap: true },
      axisTick: { show: false }
    },
    yAxis: {
      type: 'value',
      min: 0,
      splitNumber: 3,
      axisLabel: { formatter: '{value}' + unit },
      splitLine: { lineStyle: { color: 'rgba(130,153,185,.18)' } }
    },
    series: series.map(
      ([name, data], i): LineSeriesOption => ({
        type: 'line',
        name,
        data,
        connectNulls: false,
        symbol: 'circle',
        symbolSize: 5,
        showSymbol: data.filter((v) => v != null).length < 25,
        lineStyle: { width: 2 },
        areaStyle: i === 0 ? { opacity: 0.07 } : undefined
      })
    )
  }
}
const apiChart = computed(() => {
  const points = view.value?.trend ?? []
  const key = metric.value
  if (key === 'latency')
    return chart(
      [
        ['P95', points.map((p) => p.stats?.p95 ?? null)],
        ['均值', points.map((p) => p.stats?.avgMs ?? null)],
        ['P99', points.map((p) => p.stats?.p99 ?? null)]
      ],
      ' ms'
    )
  return chart(
    [[metrics[key], points.map((p) => p.stats?.[key] ?? null)]],
    key === 'errorRate' ? '%' : ''
  )
})
const resourceChart = computed(() => {
  const data = new Map(view.value?.resources.map((row) => [Number(row.at), row]))
  const points = (view.value?.trend ?? []).map((pt) => data.get(Number(pt.at)))
  const key = resource.value
  if (key === 'cpu')
    return chart(
      [
        ['整机', points.map((p) => p?.cpu ?? null)],
        ['进程', points.map((p) => p?.processCpu ?? null)]
      ],
      '%'
    )
  if (key === 'memory')
    return chart(
      [
        ['物理内存', points.map((p) => p?.memory ?? null)],
        ['JVM 堆', points.map((p) => p?.heap ?? null)]
      ],
      '%'
    )
  return chart(
    [[resources[key], points.map((p) => p?.[key] ?? null)]],
    key === 'gcMillis' ? ' ms' : '%'
  )
})

let version = 0
async function refresh() {
  const id = ++version
  loading.value = true
  try {
    const result = await getPerformance(range.value, selected.value)
    if (id !== version) return
    view.value = result
    error.value = false
  } catch {
    if (id === version) error.value = true
  } finally {
    if (id === version) loading.value = false
  }
}
function select(item?: ApiRoute) {
  selected.value = item ? { method: item.method, route: item.route } : undefined
}
watch(
  [range, selected],
  () => {
    view.value = undefined
    page.value = 1
    void refresh()
  },
  { immediate: true }
)
let timer: number | undefined
const start = () => {
  if (timer != null) return
  timer = window.setInterval(() => {
    if (automatic.value && !document.hidden && !loading.value && !compare.value) void refresh()
  }, 5000)
}
const stop = () => {
  window.clearInterval(timer)
  timer = undefined
}
onMounted(start)
onActivated(start)
onDeactivated(stop)
onBeforeUnmount(stop)
</script>

<style lang="scss" scoped>
.performance {
  --ops-accent: #155db5;
  display: grid;
  gap: 14px;
  grid-template-columns: minmax(0, 1fr);
  font-variant-numeric: tabular-nums;
  font-size: 14px;
}
html.dark .performance {
  --ops-accent: #8adeff;
}
.charts .panel {
  overflow: clip;
}
.time,
.scope h2,
.ranking h2 {
  margin-right: auto;
  overflow-wrap: anywhere;
}
.tools .el-button + .el-button {
  margin-left: 0;
}
.tools :deep(.el-switch__label) {
  color: var(--el-text-color-primary);
}
.scope h2 {
  font-size: 16px;
  min-width: 0;
}
.metrics,
.charts {
  display: grid;
  gap: 14px;
  grid-template-columns: repeat(4, minmax(0, 1fr));
}
.charts {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
.reading {
  display: grid;
  gap: 6px;
}
.reading span,
.note,
.rank small,
.empty {
  font-size: 13px;
  color: var(--el-text-color-regular);
}
.reading strong {
  font-size: 26px;
  letter-spacing: -0.02em;
}
.reading small {
  font-size: 14px;
  font-weight: 500;
}
.empty {
  display: grid;
  place-items: center;
  height: 196px;
}
.note {
  margin-top: 6px;
}
.warn {
  color: var(--el-color-warning);
}
.el-select {
  width: 134px;
}
.el-input {
  width: 192px;
}
.rank-grid {
  display: grid;
  align-items: center;
  grid-template-columns: minmax(0, 2.7fr) 1fr 0.7fr 0.75fr 1fr 1fr;
  gap: 16px;
  padding: 10px 8px;
}
.titles {
  font-size: 12px;
  color: var(--el-text-color-regular);
  padding-top: 12px;
}
.rank {
  border-top: 1px solid var(--el-border-color-lighter);
  font-size: 13px;
}
.rank:hover,
.rank.chosen {
  background: var(--el-fill-color-light);
  border-radius: 8px;
}
.rank > button:first-child {
  border: none;
  display: flex;
  align-items: center;
  gap: 12px;
  background: none;
  color: inherit;
  text-align: left;
  cursor: pointer;
  font: inherit;
  min-width: 0;
  padding: 0;
}
.rank > button:first-child:hover b,
.chosen b {
  color: var(--ops-accent);
}
.ordinal {
  color: var(--el-text-color-secondary);
  min-width: 1em;
}
.path {
  display: grid;
  gap: 3px;
  min-width: 0;
  overflow-wrap: anywhere;
}
.path b {
  font-weight: 500;
}
.path small {
  font-size: 12px;
}
.rank > span small {
  display: none;
}
.delay i {
  display: block;
  height: 3px;
  margin-top: 5px;
  background: var(--ops-accent);
  border-radius: 3px;
}
.footer {
  margin-top: 12px;
}
@media (max-width: 1120px) {
  .metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .rank-grid {
    gap: 8px;
  }
}
@media (max-width: 920px) {
  .charts {
    grid-template-columns: minmax(0, 1fr);
  }
  .rank {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .rank > button:first-child {
    grid-column: 1/-1;
  }
  .rank > span small {
    display: inline;
  }
  .titles {
    display: none;
  }
  .el-input {
    width: 100%;
  }
}
@media (max-width: 540px) {
  .reading {
    padding: 12px !important;
  }
  .reading strong {
    font-size: 21px;
  }
  .reading span {
    font-size: 12px;
  }
  .metrics {
    gap: 8px;
  }
  .time {
    width: 100%;
  }
  .rank {
    padding: 12px 0;
  }
}
</style>
