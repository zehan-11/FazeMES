<template>
  <el-dialog
    v-model="open"
    title="生产大屏 · 优化实测"
    width="min(830px, 95vw)"
    class="ops-comparison"
    append-to-body
  >
    <div v-if="current" class="experiment">
      <p class="caption"
        >独立环境存档 · {{ current.date }} · JMeter · {{ current.rounds }} 轮 ×
        {{ current.seconds }} 秒 · 预热 {{ current.warmup }} 秒</p
      >
      <div class="switcher">
        <el-radio-group v-model="users" size="small" aria-label="并发用户">
          <el-radio-button v-for="row in reports" :key="row.users" :value="row.users"
            >{{ row.users }} 并发</el-radio-button
          >
        </el-radio-group>
        <div class="legend"><span>优化前</span><span>优化后</span></div>
      </div>
      <div class="headline">
        <div
          >平均响应时间 <strong>{{ change('avg') }}</strong></div
        >
        <div
          >每请求 SQL <strong>{{ change('sql') }}</strong></div
        >
        <div
          >吞吐量 <strong>{{ change('throughput') }}</strong></div
        >
      </div>
      <el-alert
        v-if="current.after.p95 > current.before.p95"
        type="warning"
        :closable="false"
        :title="
          '本档 P95 上升 ' +
          (current.after.p95 - current.before.p95) +
          ' ms，部分请求仍有延迟波动。'
        "
      />
      <div class="measurements">
        <div v-for="[key, label, unit] in metrics" :key="key" class="measure">
          <div>{{ label }}</div>
          <div class="pairs">
            <div v-for="variant in variants" :key="variant">
              <div class="track">
                <span :style="{ width: width(key, variant) + '%' }"></span>
              </div>
              <b>{{ fmt(current[variant][key]) }} {{ unit }}</b>
            </div>
          </div>
        </div>
      </div>
      <p
        >固定 25 张开工工单、73
        行物料需求。大屏从逐单读取详情改为批量汇总需求、库存、预留和净领用量。两组都检出 11
        张缺料工单。</p
      >
      <p class="caption"
        >每行独立刻度。耗时为客户端测量，CPU
        为同期整机均值。相同时间内完成的请求量会随吞吐量改变。</p
      >
    </div>
    <el-empty v-else description="暂无已核验的对照实验" />
  </el-dialog>
</template>

<script setup lang="ts">
import evidence from './dashboard-benchmark.json'
const open = defineModel<boolean>()
const metrics = [
  ['avg', '平均响应', 'ms'],
  ['p95', 'P95', 'ms'],
  ['p99', 'P99', 'ms'],
  ['throughput', '吞吐量', '次/s'],
  ['sql', '每请求 SQL', '次'],
  ['sqlMs', 'SQL 耗时 / 请求', 'ms'],
  ['cpu', '整机 CPU', '%'],
  ['errorRate', '错误率', '%'],
  ['n', '请求量', '次']
] as const
type Metric = (typeof metrics)[number][0]
type Values = Record<Metric, number>
type Experiment = {
  users: number
  date: string
  rounds: number
  seconds: number
  warmup: number
  before: Values
  after: Values
}
const variants = ['before', 'after'] as const
const reports: Experiment[] = evidence
const users = ref(reports.find((x) => x.users === 10)?.users ?? reports[0]?.users)
const current = computed(() => reports.find((r) => r.users === users.value))
const fmt = (n: number) => n.toLocaleString('zh-CN', { maximumFractionDigits: 2 })
function width(key: Metric, variant: 'before' | 'after') {
  const r = current.value
  if (!r) return 0
  return (100 * r[variant][key]) / Math.max(0.0001, r.before[key], r.after[key])
}
function change(key: Metric) {
  const r = current.value
  if (!r?.before[key]) return '—'
  const diff = (r.after[key] / r.before[key] - 1) * 100
  return (diff > 0 ? '+' : '') + diff.toFixed(1) + '%'
}
</script>

<style scoped lang="scss">
.experiment {
  --ops-gain: #155db5;
  font-variant-numeric: tabular-nums;
  color: var(--el-text-color-primary);
  font-size: 14px;
  line-height: 1.5;
}
html.dark .experiment {
  --ops-gain: #70dcf8;
}
.caption {
  color: var(--el-text-color-regular);
  font-size: 13px;
}
.switcher,
.legend,
.headline,
.pairs > div {
  display: flex;
  align-items: center;
  gap: 12px;
}
.switcher {
  justify-content: space-between;
  flex-wrap: wrap;
  margin: 16px 0;
}
.legend {
  font-size: 13px;
}
.legend span::before {
  content: '';
  display: inline-block;
  width: 9px;
  height: 9px;
  background: #97a8c0;
  border-radius: 50%;
  margin-right: 6px;
}
.legend span + span::before,
.pairs > div + div .track span {
  background: var(--ops-gain);
}
.headline {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  margin: 12px 0 16px;
}
.headline > div {
  padding: 10px 14px;
  background: var(--el-fill-color-light);
  border-radius: 10px;
  font-size: 13px;
}
.headline strong {
  display: block;
  color: var(--ops-gain);
  font-size: 24px;
}
.measure {
  display: grid;
  grid-template-columns: 130px 1fr;
  gap: 14px;
  align-items: center;
  border-top: 1px solid var(--el-border-color-lighter);
  padding: 5px 0;
  font-size: 13px;
}
.pairs > div {
  line-height: 17px;
  gap: 8px;
}
.pairs b {
  min-width: 98px;
  text-align: right;
  font-weight: 500;
}
.track {
  flex: 1;
}
.track span {
  height: 6px;
  display: block;
  background: #97a8c0;
  border-radius: 5px;
}
@media (max-width: 560px) {
  .headline {
    gap: 5px;
  }
  .headline > div {
    padding: 8px;
    font-size: 12px;
  }
  .headline strong {
    font-size: 16px;
  }
  .measure {
    grid-template-columns: 90px 1fr;
    gap: 6px;
  }
  .pairs b {
    min-width: 70px;
    font-size: 12px;
  }
  .switcher :deep(.el-radio-button__inner) {
    padding: 7px;
  }
}
</style>
