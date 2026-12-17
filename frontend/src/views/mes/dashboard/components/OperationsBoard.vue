<template>
  <main class="board" :style="{ '--accent': palette[mode] }">
    <section class="summary">
      <article v-for="[name, value] in metrics" :key="name"
        ><span>{{ name }}</span
        ><strong>{{ value }}</strong></article
      >
    </section>
    <section class="plot">
      <h2>{{ titles[mode] }}</h2>
      <div class="chart"><Echart :key="mode" :options="chart" height="100%" /></div>
    </section>
    <section class="list">
      <h2>{{ subtitles[mode] }}</h2>
      <div class="entries">
        <article v-for="(entry, i) in entries" :key="i">
          <span class="index">{{ String(i + 1).padStart(2, '0') }}</span>
          <div
            ><strong>{{ entry[0] }}</strong
            ><small>{{ entry[1] }}</small></div
          >
        </article>
        <p v-if="!entries.length">当前范围暂无记录</p>
      </div>
    </section>
    <footer>{{ note }}</footer>
  </main>
</template>
<script setup lang="ts">
import { Echart } from '@/components/Echart'
import type { EChartsOption } from 'echarts'
import type { ProductionDashboard } from '@/api/mes/dashboard'
import dayjs from 'dayjs'
const props = defineProps<{
  mode: 'quality' | 'warehouse' | 'equipment' | 'decision'
  data: ProductionDashboard
}>()
const palette = {
  quality: '#56ebc3',
  warehouse: '#ffbf68',
  equipment: '#68cbff',
  decision: '#b19bff'
}
const titles = {
  quality: '近 7 日 · 报工合格率 (%)',
  warehouse: '所选日 · 各仓出入库流水 (笔)',
  equipment: '设备台账 · 状态分布',
  decision: '工单进度 · 优先关注完成比例较低的工单 (%)'
}
const subtitles = {
  quality: '最近完成报工',
  warehouse: '当前库存明细',
  equipment: '设备运行清单',
  decision: '处置建议 · 规则分析'
}
const stock = computed(() => props.data.warehouses || [])
const sum = (key: 'stockLines' | 'inbound' | 'outbound' | 'held') =>
  stock.value.reduce((n, w) => n + Number(w[key]), 0)
const count = (status: number) =>
  Number(props.data.devices.find((x) => x.status === status)?.count || 0)
const rate = (n: number | string, total: number | string) =>
  Number(total) > 0 ? Number(((Number(n) * 100) / Number(total)).toFixed(2)) : null
const pct = (n: number | string, t: number | string) => (Number(t) > 0 ? rate(n, t) + '%' : '—')
const metrics = computed(() => {
  const d = props.data
  switch (props.mode) {
    case 'quality':
      return [
        ['报工合格率', pct(d.qualified, d.produced)],
        ['合格数量', Number(d.qualified)],
        ['不合格数量', Number(d.rejected)],
        ['过程待检', d.pendingInspection]
      ]
    case 'warehouse':
      return [
        ['正库存记录', sum('stockLines')],
        ['冻结或质检锁定', sum('held')],
        ['当日入库笔数', sum('inbound')],
        ['当日出库笔数', sum('outbound')]
      ]
    case 'equipment':
      return [
        ['生产中', count(2)],
        ['停机', count(1)],
        ['维护中', count(3)],
        ['活动安灯', d.activeAndon]
      ]
    default:
      return [
        ['产量 / 任务目标', pct(d.produced, d.target)],
        ['缺料工单', d.shortageWorkOrderCount ?? '—'],
        ['待检单', d.pendingInspection],
        ['活动安灯', d.activeAndon]
      ]
  }
})
const orders = computed(() =>
  props.data.workOrders
    .map((o) => ({ name: o.code, value: rate(o.producedQuantity, o.quantity) }))
    .filter((o) => o.value !== null)
    .sort((a, b) => Number(a.value) - Number(b.value))
    .slice(0, 8)
)
const entries = computed(() => {
  const d = props.data
  switch (props.mode) {
    case 'quality':
      return d.recent.map((f) => [
        dayjs(f.reportedAt).format('HH:mm:ss') +
          ' · ' +
          (d.workstations.find((s) => s.id === f.stationId)?.name || '现场'),
        '报工 ' + Number(f.produced) + '　不合格 ' + Number(f.rejected)
      ])
    case 'warehouse':
      return stock.value.map((w) => [
        w.name + ' · ' + w.code,
        '正库存 ' + w.stockLines + ' 条　锁定 ' + w.held + ' 条'
      ])
    case 'equipment':
      return d.machines.map((m) => [
        m.name,
        m.code +
          ' · ' +
          (['未知', '停机', '生产中', '维护中'][m.status] || '未知') +
          (d.alerts.some((a) => a.stationId === m.stationId) ? ' · 活动安灯' : '')
      ])
    default: {
      const items: string[][] = []
      if (d.activeAndon)
        items.push([
          '核实现场安灯',
          d.activeAndon + ' 条未关闭，优先核实 ' + (d.alerts[0]?.reason || '异常原因')
        ])
      if (d.shortageWorkOrderCount)
        items.push([
          '安排补料',
          '全厂 ' + d.shortageWorkOrderCount + ' 张缺料工单，核对可用库存与预计到料时间'
        ])
      if (d.pendingInspection)
        items.push(['安排过程检验', d.pendingInspection + ' 张待检单，请核实放行条件'])
      if (count(3)) items.push(['复核维护计划', count(3) + ' 台设备维护中，核查受影响的工位'])
      if (orders.value.length && Number(orders.value[0].value) < 100)
        items.push([
          '检查工单进度',
          orders.value[0].name + ' 已完成 ' + orders.value[0].value + '%，请核对交期及剩余工序'
        ])
      return items.length ? items : [['暂无待处理提示', '当前指标未触发规则']]
    }
  }
})
const note = computed(
  () =>
    ({
      warehouse: '全厂口径 · 库存按当前正库存记录计数，出入库按所选日期统计，不含调拨。',
      quality: '无报工日期留空 · 合格率按合格数量除以完成报工产量计算。',
      equipment: '台账为当前状态，清单最多 120 台。安灯按工位关联。',
      decision: '按当前加载的最多 30 张工单排序，缺料按全厂统计。建议仅供核查，不会自动执行。'
    })[props.mode]
)
const chart = computed<EChartsOption>(() => {
  const d = props.data
  if (props.mode === 'equipment')
    return {
      color: ['#42dfbf', '#8499b5', '#ffbd68'],
      tooltip: { trigger: 'item' },
      series: [
        {
          type: 'pie',
          radius: ['42%', '68%'],
          label: { color: '#cce9ff', formatter: '{b} {c}' },
          data: [
            { name: '生产中', value: count(2) },
            { name: '停机', value: count(1) },
            { name: '维护中', value: count(3) }
          ]
        }
      ]
    }
  const quality = props.mode === 'quality',
    warehouse = props.mode === 'warehouse'
  const days = Array.from({ length: 7 }, (_, i) =>
    dayjs(d.date)
      .subtract(6 - i, 'day')
      .format('YYYY-MM-DD')
  )
  const names = quality
    ? days.map((s) => s.slice(5))
    : warehouse
      ? stock.value.map((w) => w.name + ' ' + w.code)
      : orders.value.map((o) => o.name)
  const values = quality
    ? days.map((day) => {
        const r = d.trend.find((t) => String(t.day).slice(0, 10) === day)
        return r ? (rate(r.qualified, r.produced) ?? '-') : '-'
      })
    : warehouse
      ? stock.value.map((w) => Number(w.inbound))
      : orders.value.map((o) => Number(o.value))
  return {
    color: [palette[props.mode], '#51bafa'],
    tooltip: { trigger: 'axis', renderMode: 'richText' },
    grid: { left: 20, right: 30, bottom: 20, top: 52, containLabel: true },
    legend: { top: 0, textStyle: { color: '#cce9ff' } },
    xAxis: {
      type: 'category',
      data: names,
      axisLabel: {
        color: '#aed1e8',
        rotate: quality ? 0 : 30,
        interval: 0,
        width: 112,
        overflow: 'truncate'
      }
    },
    yAxis: {
      type: 'value',
      max: quality ? 100 : undefined,
      splitNumber: 4,
      scale: quality,
      axisLabel: { color: '#aed1e8' },
      splitLine: { lineStyle: { color: '#17364a' } }
    },
    series: warehouse
      ? [
          { type: 'bar', name: '入库', data: values },
          { type: 'bar', name: '出库', data: stock.value.map((w) => Number(w.outbound)) }
        ]
      : [
          {
            type: quality ? 'line' : 'bar',
            name: quality ? '合格率' : '完成比例',
            data: values,
            label: { show: true, position: 'top', color: '#e1f5ff', formatter: '{c}%' }
          }
        ]
  }
})
</script>
<style scoped>
.board {
  display: grid;
  min-height: 460px;
  flex: 1;
  grid-template-columns: minmax(0, 1.8fr) minmax(270px, 1fr);
  grid-template-rows: auto minmax(310px, 1fr) auto;
  gap: 14px;
}

.summary {
  grid-column: 1/-1;
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 14px;
}

.summary article,
.plot,
.list {
  padding: clamp(12px, 1.6vw, 28px);
  background: linear-gradient(135deg, #102e43, #071521);
  border: 1px solid #23455c;
  border-radius: 12px;
}

.summary article {
  color: #a8c7da;
  border-top: 2px solid var(--accent);
}

.summary strong {
  display: block;
  margin-top: 7px;
  font-size: clamp(24px, 3.25vw, 60px);
  color: var(--accent);
  font-variant-numeric: tabular-nums;
}

.plot,
.list {
  display: flex;
  flex-direction: column;
  min-height: 0;
}

h2 {
  margin: 0 0 16px;
  font-size: 17px;
  color: #e0f4ff;
}

.chart,
.entries {
  flex: 1;
  min-height: 0;
}

.entries {
  overflow: auto;
  scrollbar-width: thin;
}

.entries article {
  display: flex;
  padding: 14px 0;
  border-bottom: 1px solid #234259;
  gap: 14px;
}

.index {
  font-family: monospace;
  color: var(--accent);
}

small {
  display: block;
  margin-top: 6px;
  line-height: 1.6;
  color: #9ec0d4;
}

footer {
  grid-column: 1/-1;
  font-size: 12px;
  color: #98b7cb;
}

@media (width <= 800px) {
  .board {
    grid-template-columns: 1fr;
    grid-template-rows: auto 340px 310px auto;
  }

  .summary {
    grid-template-columns: repeat(2, 1fr);
  }
}
</style>
