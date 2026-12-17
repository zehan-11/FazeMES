<template>
  <div class="report-preview">
    <template v-if="host">
      <div class="summary">
        <div v-for="(label, key) in hostKeys" :key="key">
          <small>{{ label }}</small
          ><b>{{ percent(host.metrics[key]) }}</b>
        </div>
      </div>
      <p v-if="host.unavailable.length" class="note"
        >采集缺失 · {{ host.unavailable.join('、') }}</p
      >
      <h3>主机与 JVM</h3>
      <p class="muted"
        >{{ formatDate(host.sampledAt) }} · {{ host.osName }} · {{ host.processors }} 核 · Java
        {{ host.javaVersion }}</p
      >
      <div class="facts">
        <div><small>运行时间</small>{{ duration(host.uptimeMillis) }}</div>
        <div
          ><small>堆内存 / 上限</small>{{ bytes(host.metrics.heapUsed) }} /
          {{ bytes(host.heapMax) }}</div
        >
        <div
          ><small>活跃 / 阻塞 / 死锁线程</small>{{ host.metrics.threads }} /
          {{ host.metrics.blocked ?? '—' }} / {{ host.metrics.deadlocked ?? '—' }}</div
        >
        <div><small>累计 GC</small>{{ host.gcCount }} 次 · {{ host.gcMillis }} ms</div>
        <div
          ><small>磁盘采样</small>{{ host.diskAt ? formatDate(host.diskAt, 'HH:mm:ss') : '—' }}</div
        >
        <div><small>进程 CPU</small>{{ percent(host.metrics.processCpu) }}</div>
      </div>
      <div v-for="(d, i) in host.disks" :key="i" class="disk-line">
        <b>{{ d.volume }}</b>
        <div class="track"
          ><span :style="{ width: percent(d.total ? 100 * (1 - d.usable / d.total) : 0) }"></span
        ></div>
        <span>可用 {{ bytes(d.usable) }} / {{ bytes(d.total) }}</span>
      </div>
      <h3>数据库与缓存</h3>
      <p class="muted"
        >连接池采样 {{ host.databaseAt ? formatDate(host.databaseAt) : '—' }} · Redis 内存
        {{ bytes(host.metrics.redisMemory) }} · {{ host.metrics.redisClients ?? '—' }} 个连接 ·
        命中率 {{ percent(host.metrics.redisHitRate) }}</p
      >
      <div v-if="host.pools.length" class="table-wrap">
        <table>
          <thead
            ><tr
              ><th>连接池</th><th>活跃 / 上限</th><th>空闲</th><th>等待</th><th>累计错误</th></tr
            ></thead
          >
          <tbody
            ><tr v-for="(pool, i) in host.pools" :key="i"
              ><td>{{ pool.type }} · {{ pool.enabled ? '启用' : '未启用' }}</td
              ><td>{{ pool.active }} / {{ pool.maxActive }}</td
              ><td>{{ pool.idle }}</td
              ><td>{{ pool.waiting }}</td
              ><td>{{ pool.errors }}</td></tr
            ></tbody
          >
        </table>
      </div>
      <p v-else class="muted">没有可用的连接池快照</p>
      <h3>服务状态</h3>
      <div class="services">
        <div v-for="s in host.services" :key="s.key">
          <span>{{ s.name }}</span>
          <b :class="{ good: s.status === 'UP', bad: s.status === 'DOWN' }">{{
            serviceStates[s.status]
          }}</b>
          <small v-if="s.checkedAt"
            >{{ formatDate(s.checkedAt, 'HH:mm:ss') }} ·
            {{ s.latencyMs == null ? '—' : s.latencyMs + ' ms' }}
            {{ s.reason ? reasons[s.reason] : '' }}</small
          >
        </div>
      </div>
    </template>
    <template v-else-if="perf">
      <div class="summary">
        <div
          ><small>请求量</small><b>{{ perf.summary.requests }}</b></div
        >
        <div
          ><small>P95</small
          ><b>{{ perf.summary.requests ? perf.summary.p95 + ' ms' : '—' }}</b></div
        >
        <div
          ><small>慢请求</small><b>{{ perf.summary.slowRequests }}</b></div
        >
        <div
          ><small>错误率</small
          ><b>{{ perf.summary.requests ? percent(perf.summary.errorRate) : '—' }}</b></div
        >
      </div>
      <p class="muted"
        >{{ formatDate(perf.from) }} 至 {{ formatDate(perf.to, 'HH:mm:ss') }} · 慢请求 ≥
        {{ perf.slowMs }} ms</p
      >
      <p v-if="perf.delayed || perf.dropped" class="note"
        >存在延迟或缺失 · 本次启动已丢弃 {{ perf.dropped }} 条统计</p
      >
      <h3>接口响应 · 按 P95 排序</h3>
      <p class="muted"
        >系统错误 {{ perf.summary.systemErrors }} · 业务错误 {{ perf.summary.businessErrors }} ·
        访问拒绝 {{ perf.summary.denied }} · SQL 总耗时 {{ fmt(perf.summary.sqlMs) }} ms</p
      >
      <div v-if="perf.ranking.length" class="table-wrap">
        <table>
          <thead
            ><tr
              ><th>接口</th><th>请求</th><th>平均 ms</th><th>P95 ms</th><th>慢请求</th
              ><th>错误率</th></tr
            ></thead
          >
          <tbody
            ><tr v-for="r in perf.ranking" :key="r.method + r.route"
              ><td class="route">{{ r.method }} {{ r.route }}</td
              ><td>{{ r.stats.requests }}</td
              ><td>{{ fmt(r.stats.avgMs) }}</td
              ><td>{{ r.stats.p95 }}</td
              ><td>{{ r.stats.slowRequests }}</td
              ><td>{{ percent(r.stats.errorRate) }}</td></tr
            ></tbody
          >
        </table>
      </div>
      <p v-else class="muted">本时段没有请求样本</p>
      <h3>同期资源</h3>
      <div class="facts">
        <div><small>CPU 峰值</small>{{ percent(peak('cpu')) }}</div>
        <div><small>内存峰值</small>{{ percent(peak('memory')) }}</div>
        <div><small>连接池占用峰值</small>{{ percent(peak('poolUsage')) }}</div>
      </div>
      <details>
        <summary>分钟明细 · {{ perf.resources.length }} 个资源采样分钟</summary>
        <div class="table-wrap">
          <table>
            <thead
              ><tr
                ><th>时间</th><th>请求</th><th>P95 ms</th><th>错误</th><th>CPU</th><th>内存</th
                ><th>堆</th><th>GC ms</th></tr
              ></thead
            >
            <tbody
              ><tr v-for="p in minutes" :key="p.at">
                <td>{{ formatDate(p.at, 'HH:mm') }}</td
                ><td>{{ p.traffic?.requests ?? '—' }}</td
                ><td>{{ p.traffic?.p95 ?? '—' }}</td
                ><td>{{ p.traffic?.errors ?? '—' }}</td> <td>{{ percent(p.host?.cpu) }}</td
                ><td>{{ percent(p.host?.memory) }}</td
                ><td>{{ percent(p.host?.heap) }}</td
                ><td>{{ fmt(p.host?.gcMillis) }}</td>
              </tr></tbody
            >
          </table>
        </div>
      </details>
      <h3>生产大屏优化对比</h3>
      <p class="muted"
        >独立 JMeter 实验存档 · {{ perf.benchmark[0].date }} · 预热
        {{ perf.benchmark[0].warmup }} 秒 · {{ perf.benchmark[0].rounds }} 轮 ×
        {{ perf.benchmark[0].seconds }} 秒</p
      >
      <div class="table-wrap">
        <table>
          <thead
            ><tr
              ><th>并发</th><th>平均 ms · 前 → 后</th><th>P95 ms · 前 → 后</th
              ><th>单次 SQL · 前 → 后</th></tr
            ></thead
          >
          <tbody
            ><tr v-for="b in perf.benchmark" :key="b.users"
              ><td>{{ b.users }}</td
              ><td>{{ fmt(b.before.avg) }} → {{ fmt(b.after.avg) }}</td>
              <td :class="{ note: b.after.p95 > b.before.p95 }"
                >{{ b.before.p95 }} → {{ b.after.p95 }}</td
              >
              <td>{{ b.before.sql }} → {{ b.after.sql }}</td></tr
            ></tbody
          >
        </table>
      </div>
    </template>
    <template v-else-if="fault">
      <div class="event">
        <div class="row">
          <h3>告警 #{{ fault.alert.id }} · {{ fault.alert.name }}</h3>
          <el-tag :type="fault.alert.state === 'RECOVERED' ? 'success' : 'warning'">{{
            states[fault.alert.state]
          }}</el-tag>
        </div>
        <p
          >{{ subjects[fault.alert.subject] || fault.alert.subject }} ·
          {{ fault.alert.severity === 'CRITICAL' ? '严重' : '警告' }} · 累计
          {{ fault.alert.occurrences }} 次异常</p
        >
        <p
          >生成报告时连续正常 {{ fault.alert.healthy }}/{{ fault.alert.required }} ·
          {{
            fault.alert.recoveredAt ? '恢复于 ' + formatDate(fault.alert.recoveredAt) : '尚未恢复'
          }}</p
        >
      </div>
      <h3>原始诊断 #{{ fault.diagnosisId }} · {{ formatDate(fault.diagnosedAt) }}</h3>
      <p>{{ fault.summary }}</p>
      <p class="muted">{{ fault.verification }}</p>
      <h3>{{
        fault.analysis.status === 'AI'
          ? 'AI 分析与建议 · ' + fault.analysis.model
          : 'AI 分析未完成 · 规则建议'
      }}</h3>
      <div v-for="check in fault.analysis.checks" :key="check.possibility" class="check">
        <b>{{ check.ref }} · {{ check.possibility }}</b>
        <p>{{ check.action }}</p>
      </div>
      <p v-if="fault.analysis.question" class="muted">待核实 · {{ fault.analysis.question }}</p>
      <details open>
        <summary>诊断依据 · {{ fault.facts.length }} 项</summary>
        <p v-for="f in fault.facts" :key="f.ref" class="fact"
          ><b>{{ f.ref }} {{ f.label }}</b> · {{ f.text }}</p
        >
      </details>
      <h3>事件经过</h3>
      <div class="timeline">
        <div v-for="(step, i) in fault.alert.steps" :key="i"
          ><small>{{ formatDate(step.at) }}</small
          ><b>{{ step.action }}</b></div
        >
      </div>
      <h3>关联日志</h3>
      <p class="muted">追踪 ID · {{ fault.alert.traceId }}</p>
      <p v-if="fault.partialLogs" class="note">仅包含可读范围内的部分记录</p>
      <p v-if="!fault.logs.length" class="muted">没有匹配的日志，文件可能已过保留期。</p>
      <div v-for="(log, i) in fault.logs" :key="i" class="log">
        <time>{{ formatDate(log.at) }}</time
        ><b>{{ log.level }}</b
        ><span>{{ log.message }}</span>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import type { ReportDocument } from '@/api/infra/ops/reports'
import { formatDate } from '@/utils/formatTime'
import { bytes, percent, duration } from './format'
import { states, subjects, reasons } from './alertFormat'
const props = defineProps<{ report: ReportDocument['report'] }>()
const host = computed(() => props.report.monitor)
const perf = computed(() => props.report.performance)
const fault = computed(() => props.report.diagnosis)
const serviceStates = { UP: '正常', DOWN: '不可用', UNKNOWN: '采样过期', NOT_CONFIGURED: '未接入' }
const hostKeys = { cpu: '系统 CPU', memory: '物理内存', heap: 'JVM 堆', poolUsage: '连接池占用' }
const fmt = (n?: number) =>
  n == null ? '—' : Number(n).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
function peak(key: 'cpu' | 'memory' | 'poolUsage') {
  const values = perf.value?.resources.map((p) => p[key]).filter((n): n is number => n != null)
  return values?.length ? Math.max(...values) : undefined
}
const minutes = computed(() => {
  const traffic = new Map(perf.value?.minutes.map((m) => [m.at, m]))
  const resources = new Map(perf.value?.resources.map((m) => [m.at, m]))
  return [...new Set([...traffic.keys(), ...resources.keys()])]
    .sort((a, b) => b - a)
    .map((at) => ({ at, traffic: traffic.get(at), host: resources.get(at) }))
})
</script>
<style scoped lang="scss">
.report-preview {
  font-size: 14px;
  line-height: 1.5;
  font-variant-numeric: tabular-nums;
  h3 {
    margin: 22px 0 10px;
  }
  small {
    display: block;
    font-size: 12px;
    color: var(--el-text-color-regular);
    margin-bottom: 5px;
  }
  .summary,
  .facts,
  .services,
  .timeline {
    display: grid;
    gap: 14px 12px;
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
  .facts {
    margin: 12px 0;
  }
  .summary,
  .event {
    border: 1px solid var(--fm-line);
    background: var(--el-fill-color-extra-light);
    padding: 14px 16px;
    border-radius: 10px;
  }
  .summary {
    grid-template-columns: repeat(4, minmax(0, 1fr));
    b {
      color: var(--fm-blue-ink);
      font-size: 20px;
    }
  }
  .disk-line,
  .log,
  .services > div {
    display: flex;
    align-items: center;
    gap: 10px;
    font-size: 13px;
  }
  .disk-line {
    margin: 10px 0;
  }
  .track {
    flex: 1;
    height: 6px;
    border-radius: 6px;
    background: var(--el-fill-color-darker);
    overflow: hidden;
  }
  .track span {
    display: block;
    height: 100%;
    border-radius: 6px;
    background: var(--el-color-primary);
  }
  .services {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .services > div {
    flex-wrap: wrap;
    justify-content: space-between;
    gap: 5px 8px;
    border-bottom: 1px solid var(--fm-line);
    padding-bottom: 8px;
  }
  .services small {
    flex-basis: 100%;
    margin: 0;
  }
  .good {
    color: var(--el-color-success);
  }
  .note {
    color: var(--el-color-warning);
  }
  .bad {
    color: var(--el-color-danger);
  }
  .table-wrap {
    max-width: 100%;
    max-height: 300px;
    overflow: auto;
    scrollbar-width: thin;
  }
  table {
    width: 100%;
    border-collapse: collapse;
    font-size: 13px;
    text-align: right;
    white-space: nowrap;
  }
  th,
  td {
    border-bottom: 1px solid var(--fm-line);
    padding: 8px;
  }
  th {
    color: var(--el-text-color-regular);
    font-weight: 500;
  }
  th:first-child,
  td:first-child {
    text-align: left;
  }
  td.route {
    white-space: normal;
    word-break: break-all;
    min-width: 160px;
  }
  details {
    margin-top: 16px;
  }
  summary {
    color: var(--fm-blue-ink);
    cursor: pointer;
  }
  .event h3 {
    margin: 0;
  }
  .check {
    border-left: 3px solid var(--el-color-primary);
    padding: 2px 12px;
    margin: 12px 0;
  }
  .check p,
  .log time {
    color: var(--el-text-color-regular);
  }
  .fact,
  .log {
    font-size: 13px;
    border-bottom: 1px solid var(--fm-line);
    padding: 7px 0;
  }
  .timeline {
    gap: 12px;
    grid-template-columns: repeat(auto-fit, minmax(146px, 1fr));
  }
  .timeline > div {
    border-top: 2px solid var(--fm-line);
    padding-top: 8px;
  }
  .log {
    flex-wrap: wrap;
  }
}
@media (max-width: 680px) {
  .report-preview {
    .facts,
    .summary,
    .timeline {
      grid-template-columns: repeat(2, minmax(0, 1fr));
    }
    .services {
      grid-template-columns: minmax(0, 1fr);
    }
    .summary b {
      font-size: 17px;
    }
  }
}
</style>
