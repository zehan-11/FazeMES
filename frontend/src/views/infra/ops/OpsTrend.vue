<template>
  <section class="panel trend" aria-label="历史趋势">
    <div class="row">
      <h2>历史趋势</h2>
      <el-select v-model="metric" aria-label="趋势指标" class="metric-selector">
        <el-option v-for="(spec, key) in metrics" :key="key" :label="spec[0]" :value="key" />
      </el-select>
    </div>
    <div class="row trend-tools">
      <el-radio-group v-model="range" size="small" aria-label="时间范围">
        <el-radio-button v-for="(label, key) in ranges" :key="key" :value="key">{{
          label
        }}</el-radio-button>
      </el-radio-group>
      <span v-if="series">{{ resolution }} · {{ count }} 个有效点</span>
    </div>
    <p v-if="error" role="alert">历史数据读取失败，请刷新重试。</p>
    <Echart v-if="count" :options="options" height="240px" :not-merge="true" />
    <div v-else-if="!error" class="no-points">{{
      series ? '所选时间内暂无有效样本' : '正在读取历史记录…'
    }}</div>
    <div v-if="count" class="row foot">
      <span
        >均值 <strong>{{ stat(false) }}</strong></span
      >
      <span
        >最高 <strong>{{ stat(true) }}</strong></span
      >
      <span>缺失采样处断开</span>
    </div>
  </section>
</template>

<script setup lang="ts">
import { Echart } from '@/components/Echart'
import type { EChartsOption } from 'echarts'
import { getOpsHistory, type OpsSeries } from '@/api/infra/ops'
import { formatDate } from '@/utils/formatTime'
import { useAppStore } from '@/store/modules/app'

const props = defineProps<{ refreshAt: number; initialRange?: string }>()
const appStore = useAppStore()
const metric = defineModel<string>({ required: true })
const ranges = {
  '15m': '15 分钟',
  '30m': '30 分钟',
  '1h': '1 小时',
  '6h': '6 小时',
  '24h': '24 小时',
  '7d': '7 天'
}
const metrics: Record<string, [string, string]> = {
  cpu: ['系统 CPU', '%'],
  processCpu: ['进程 CPU', '%'],
  memory: ['物理内存', '%'],
  disk: ['磁盘最高使用率', '%'],
  heap: ['JVM 堆使用率', '%'],
  heapUsed: ['堆内存', 'MiB'],
  nonHeapUsed: ['非堆内存', 'MiB'],
  threads: ['活跃线程', ''],
  blocked: ['阻塞线程', ''],
  deadlocked: ['死锁线程', ''],
  gcDelta: ['每次采样 GC 次数', '次'],
  gcTimeDelta: ['每次采样 GC 耗时', 'ms'],
  connections: ['活跃连接', ''],
  poolUsage: ['连接池使用率', '%'],
  waiting: ['等待连接线程', ''],
  sqlCount: ['累计 SQL 执行', '次'],
  sqlErrors: ['累计 SQL 错误', '次'],
  redisMemory: ['Redis 内存', 'MiB'],
  redisClients: ['Redis 客户端', ''],
  redisHitRate: ['Redis 命中率', '%']
}
const range = ref(props.initialRange || '15m')
const series = shallowRef<OpsSeries>()
const error = ref(false)
let version = 0
watch(
  [metric, range, () => props.refreshAt],
  async () => {
    const request = ++version
    if (series.value?.metric !== metric.value || series.value?.range !== range.value)
      series.value = undefined
    try {
      const result = await getOpsHistory(metric.value, range.value)
      if (version !== request) return
      series.value = result
      error.value = false
    } catch {
      if (version === request) error.value = true
    }
  },
  { immediate: true }
)
const resolution = computed(
  () => ({ 5: '5 秒采样', 60: '分钟均值', 900: '15 分钟均值' })[series.value?.stepSeconds ?? 5]
)
const unit = computed(() => metrics[metric.value][1])
const chartData = computed(() => {
  const data: [number, number | null][] = []
  if (!series.value) return data
  const step = series.value.stepSeconds * 1000
  let last = 0
  for (const point of series.value.points) {
    const time = Number(point.at)
    if (last && time - last > step * 1.8) data.push([last + step, null])
    data.push([
      time,
      point.value == null ? null : Number(point.value) / (unit.value === 'MiB' ? 1048576 : 1)
    ])
    last = time
  }
  return data
})
const values = computed(() =>
  chartData.value.map((p) => p[1]).filter((n): n is number => n != null)
)
const count = computed(() => values.value.length)
const display = (v: number) => Number(v.toFixed(2)).toLocaleString('zh-CN') + unit.value
const stat = (peak: boolean) =>
  display(peak ? Math.max(...values.value) : values.value.reduce((a, b) => a + b, 0) / count.value)
const options = computed<EChartsOption>(() => ({
  animation: false,
  grid: { left: 8, right: 15, top: 20, bottom: 12, containLabel: true },
  tooltip: {
    trigger: 'axis',
    confine: true,
    renderMode: 'richText',
    valueFormatter: (v) => (v == null ? '—' : display(Number(v)))
  },
  xAxis: {
    type: 'time',
    min: series.value?.from,
    max: series.value?.to,
    splitNumber: 5,
    axisLabel: {
      hideOverlap: true,
      formatter: (v: number) => formatDate(v, range.value === '7d' ? 'MM-DD HH:mm' : 'HH:mm')
    }
  },
  yAxis: {
    type: 'value',
    min: 0,
    max:
      unit.value === '%'
        ? ({ max }) => Math.min(100, Math.max(5, Math.ceil(max / 5) * 5))
        : undefined,
    splitNumber: 4,
    axisLabel: { formatter: '{value}' + unit.value }
  },
  series: [
    {
      name: metrics[metric.value][0],
      type: 'line',
      showSymbol: count.value < 12,
      symbol: 'circle',
      symbolSize: 6,
      connectNulls: false,
      data: chartData.value,
      itemStyle: { color: appStore.getIsDark ? '#7bcfff' : '#2366bb' },
      lineStyle: { width: 2 },
      areaStyle: {
        color: {
          type: 'linear',
          x: 0,
          y: 0,
          x2: 0,
          y2: 1,
          colorStops: [
            { offset: 0, color: 'rgba(55,129,221,.34)' },
            { offset: 1, color: 'rgba(55,129,221,.02)' }
          ]
        }
      }
    }
  ]
}))
</script>

<style scoped lang="scss">
.trend .metric-selector {
  width: 182px;
  max-width: 100%;
}
.trend-tools,
.foot {
  font-size: 12px;
  color: var(--el-text-color-regular);
}
.trend-tools {
  margin: 14px 0 6px;
  :deep(.el-radio-group) {
    max-width: 100%;
    flex-wrap: wrap;
    row-gap: 5px;
  }
}
.foot {
  justify-content: flex-start;
  gap: 20px;
}
.foot strong {
  color: var(--el-text-color-primary);
  margin-left: 4px;
}
.no-points {
  height: 240px;
  display: grid;
  place-items: center;
  color: var(--el-text-color-secondary);
}
@media (max-width: 520px) {
  .trend-tools :deep(.el-radio-button__inner) {
    padding: 6px 7px;
  }
}
</style>
