<template>
  <section class="panel log-panel" aria-label="日志管理">
    <div class="row toolbar">
      <h2>日志检索</h2>
      <div class="row">
        <el-switch v-model="live" active-text="跟踪最新" aria-label="每五秒刷新日志" />
        <el-button :loading="busy" @click="apply"
          ><Icon icon="ep:refresh" class="mr-6px" />刷新</el-button
        >
        <el-button
          type="primary"
          :disabled="!result?.total || failed || busy"
          :loading="exporting"
          @click="download"
        >
          <Icon icon="ep:download" class="mr-6px" />导出 JSON
        </el-button>
      </div>
    </div>
    <div class="categories" aria-label="日志分类">
      <button
        v-for="(name, key) in categories"
        :key="key"
        type="button"
        :aria-pressed="kind === key"
        @click="changeCategory(key)"
        >{{ name }}</button
      >
    </div>
    <form class="filters" @submit.prevent="apply">
      <el-input
        v-model="draft.keyword"
        placeholder="关键词、异常类或处理方法"
        aria-label="关键词"
        maxlength="100"
        clearable
      />
      <el-select v-model="draft.level" placeholder="全部等级" clearable aria-label="日志等级">
        <el-option v-for="level in levels" :key="level" :label="level" :value="level" />
      </el-select>
      <el-input
        v-model="draft.route"
        placeholder="接口路径"
        aria-label="接口路径"
        clearable
        maxlength="240"
      />
      <el-select v-model="draft.source" aria-label="日志来源" @change="draft.archive = ''">
        <el-option value="all" label="当前及归档" />
        <el-option value="active" label="当前文件" />
        <el-option value="archive" label="历史归档" />
      </el-select>
      <div class="row commands">
        <el-button type="primary" native-type="submit" :disabled="busy">查询</el-button>
        <el-button @click="reset">重置</el-button>
        <el-button link type="primary" @click="advanced = !advanced"
          >{{ advanced ? '收起' : '更多筛选' }}
          <Icon :icon="advanced ? 'ep:arrow-up' : 'ep:arrow-down'" />
        </el-button>
      </div>
      <div v-if="advanced" class="more">
        <el-date-picker
          v-model="windowRange"
          type="datetimerange"
          start-placeholder="开始时间"
          end-placeholder="结束时间"
          :shortcuts="shortcuts"
          range-separator="至"
          :editable="false"
        />
        <el-input
          v-model="draft.traceId"
          placeholder="完整追踪 ID"
          aria-label="追踪 ID"
          clearable
          maxlength="32"
        />
        <el-select v-model="draft.instance" clearable placeholder="服务实例" aria-label="服务实例">
          <el-option v-if="result?.instance" :label="result.instance" :value="result.instance" />
        </el-select>
      </div>
      <el-select
        v-if="draft.source === 'archive'"
        v-model="draft.archive"
        class="archive-picker"
        clearable
        filterable
        placeholder="全部归档文件"
        aria-label="归档文件"
      >
        <el-option v-for="file in result?.archives || []" :key="file" :label="file" :value="file" />
      </el-select>
    </form>
    <el-alert
      v-if="failed"
      type="error"
      :closable="false"
      title="读取失败，请检查日志权限与服务连接。"
    />
    <el-alert
      v-else-if="result?.partial"
      type="warning"
      :closable="false"
      :title="'仅显示可读取的部分记录，跳过 ' + result.skipped + ' 行。可指定归档文件继续查找。'"
    />
    <div class="row summary muted" role="status">
      <span v-if="result"
        >匹配 {{ result.total }} 条 · {{ result.instance }} · 截至 {{ stamp(result.until) }}</span
      >
      <span v-else-if="busy">正在读取日志</span>
      <span>每次最多导出 1,000 条脱敏记录</span>
    </div>
    <el-table
      class="log-table"
      :data="result?.rows || []"
      row-class-name="log-row"
      empty-text="没有匹配的日志"
      max-height="520"
      @row-click="showDetails"
    >
      <el-table-column label="时间" min-width="136">
        <template #default="{ row }">
          <span class="clock">{{ formatDate(row.entry.time, 'HH:mm:ss.SSS') }}</span>
          <small>{{ formatDate(row.entry.time, 'YYYY-MM-DD') }}</small>
        </template>
      </el-table-column>
      <el-table-column label="类别 / 等级" min-width="110">
        <template #default="{ row }">
          <span>{{ categories[row.entry.category] }}</span>
          <small
            ><el-tag size="small" :type="tone(row.entry.level)" effect="light">{{
              row.entry.level
            }}</el-tag></small
          >
        </template>
      </el-table-column>
      <el-table-column label="事件与接口" min-width="270">
        <template #default="{ row }">
          <b>{{ row.entry.message }}</b>
          <span v-if="row.entry.rootCause" class="cause"> · {{ short(row.entry.rootCause) }}</span>
          <small
            >{{ row.entry.method }}
            {{ row.entry.route || row.entry.handler || row.entry.logger }}</small
          >
        </template>
      </el-table-column>
      <el-table-column label="HTTP / 业务码" min-width="120">
        <template #default="{ row }">
          {{ row.entry.httpStatus ?? '—' }} / {{ row.entry.code ?? '—' }}
          <small v-if="row.entry.durationMs != null">{{ row.entry.durationMs }} ms</small>
        </template>
      </el-table-column>
      <el-table-column label="追踪 ID" min-width="134">
        <template #default="{ row }">
          <code v-if="row.entry.traceId" :title="row.entry.traceId"
            >{{ row.entry.traceId.slice(0, 10) }}…</code
          >
          <span v-else>—</span>
          <small>{{ row.file.includes('-') ? '历史归档' : '当前文件' }}</small>
        </template>
      </el-table-column>
      <el-table-column label="详情" width="84" fixed="right">
        <template #default="{ row }"
          ><el-button link type="primary" @click.stop="showDetails(row)">{{
            row.entry.traceId ? '追踪' : '查看'
          }}</el-button></template
        >
      </el-table-column>
    </el-table>
    <div class="compact-logs">
      <p v-if="result && !result.rows.length">没有匹配的日志</p>
      <button
        v-for="(item, index) in result?.rows || []"
        :key="index"
        type="button"
        @click="showDetails(item)"
      >
        <span class="row">
          <b>{{ categories[item.entry.category] }} · {{ item.entry.level }}</b>
          <time>{{ formatDate(item.entry.time, 'MM-DD HH:mm:ss') }}</time>
        </span>
        <span
          >{{ item.entry.message
          }}{{ item.entry.rootCause ? ' · ' + short(item.entry.rootCause) : '' }}</span
        >
        <small
          >{{ item.entry.method }}
          {{ item.entry.route || item.entry.handler || item.entry.logger }}</small
        >
        <small v-if="item.entry.httpStatus"
          >HTTP {{ item.entry.httpStatus }} · 业务码 {{ item.entry.code ?? '—' }} ·
          {{ item.entry.durationMs }} ms</small
        >
      </button>
    </div>
    <div class="row paging">
      <span v-if="result && result.total > result.limit" class="muted"
        >仅可翻阅最近 {{ result.limit }} 条，请缩小范围</span
      >
      <el-pagination
        small
        background
        layout="prev, pager, next"
        :pager-count="5"
        :current-page="pageNo"
        :total="Math.min(result?.total || 0, result?.limit || 0)"
        :page-size="20"
        @current-change="nextPage"
      />
    </div>
    <el-drawer
      v-model="drawer"
      class="ops-log-drawer"
      title="日志详情"
      size="min(620px, 100vw)"
      destroy-on-close
      append-to-body
    >
      <div v-if="selected" class="details">
        <h3>{{ selected.entry.message }}</h3>
        <dl>
          <dt>文件</dt><dd>{{ selected.file }}</dd> <dt>时间</dt
          ><dd>{{ stamp(selected.entry.time) }}</dd> <dt>服务实例</dt
          ><dd>{{ selected.entry.instance }}</dd> <dt>日志来源</dt
          ><dd>{{ selected.entry.logger || '—' }}</dd> <dt v-if="selected.entry.traceId">追踪 ID</dt
          ><dd v-if="selected.entry.traceId"
            ><code>{{ selected.entry.traceId }}</code></dd
          >
          <dt v-if="selected.entry.route">接口</dt
          ><dd v-if="selected.entry.route"
            >{{ selected.entry.method }} {{ selected.entry.route }}</dd
          >
          <dt v-if="selected.entry.handler">处理方法</dt
          ><dd v-if="selected.entry.handler">{{ selected.entry.handler }}</dd>
          <template v-if="selected.entry.sqlCount != null">
            <dt>SQL 执行</dt>
            <dd
              >{{ selected.entry.sqlCount }} 次 ·
              {{ ((selected.entry.sqlMicros ?? 0) / 1000).toFixed(2) }} ms · 异常
              {{ selected.entry.sqlErrors }} 次</dd
            >
          </template>
        </dl>
        <template v-if="selected.entry.traceId">
          <h3>请求链路</h3>
          <p v-if="tracing">正在查找关联记录…</p>
          <p v-if="traceWarning" role="alert">{{ traceWarning }}</p>
          <ol class="timeline">
            <li v-for="(item, i) in related" :key="i">
              <div
                ><time>{{ formatDate(item.entry.time, 'HH:mm:ss.SSS') }}</time>
                <el-tag size="small" :type="tone(item.entry.level)">{{
                  categories[item.entry.category]
                }}</el-tag>
                {{ item.entry.message }}</div
              >
              <small v-if="item.entry.durationMs != null"
                >HTTP {{ item.entry.httpStatus }} · 业务码 {{ item.entry.code ?? '—' }} ·
                {{ item.entry.durationMs }} ms</small
              >
              <small v-else>{{ item.entry.handler || item.entry.logger }}</small>
            </li>
          </ol>
        </template>
        <template v-if="cause">
          <h3>异常根因</h3>
          <p class="cause">{{ cause.rootCause }}</p>
          <p v-if="cause.exception !== cause.rootCause">外层异常 {{ cause.exception }}</p>
          <h3>调用堆栈</h3>
          <pre>{{ cause.stack?.join('\n') || '当前异常没有可显示的堆栈' }}</pre>
        </template>
      </div>
    </el-drawer>
  </section>
</template>

<script setup lang="ts">
import {
  searchOpsLogs,
  exportOpsLogs,
  type LogPage,
  type LogHit,
  type LogQuery
} from '@/api/infra/ops'
import { formatDate } from '@/utils/formatTime'
import { ElMessage } from 'element-plus'
const props = defineProps<{
  initialTrace?: string
  filter?: { category: string; from: number; to: number }
}>()
const categories: Record<string, string> = {
  '': '全部日志',
  application: '运行',
  access: '访问',
  error: '异常',
  performance: '慢请求',
  alert: '告警与恢复'
}
const levels = ['INFO', 'WARN', 'ERROR', 'DEBUG', 'TRACE', 'FATAL']
const stamp = (ms: number) => formatDate(ms, 'YYYY-MM-DD HH:mm:ss.SSS')
const short = (s: string) => s.split('.').pop()
const tone = (level: string) =>
  level === 'ERROR' || level === 'FATAL' ? 'danger' : level === 'WARN' ? 'warning' : 'info'
const shortcuts = [1, 24, 168].map((hours) => ({
  text: hours === 168 ? '最近 7 天' : '最近 ' + hours + ' 小时',
  value: () => [new Date(Date.now() - hours * 3600000), new Date()]
}))
const kind = ref('')
const draft = ref<LogQuery>({ source: 'all' })
const windowRange = ref<[Date, Date]>()
const advanced = ref(false)
const active = shallowRef<LogQuery>({ source: 'all' })
const result = shallowRef<LogPage>()
const pageNo = ref(1)
const busy = ref(false)
const live = ref(false)
const exporting = ref(false)
const failed = ref(false)
const drawer = ref(false)
const selected = shallowRef<LogHit>()
const related = shallowRef<LogHit[]>([])
const tracing = ref(false)
const traceWarning = ref('')
const cause = computed(() =>
  selected.value?.entry.rootCause
    ? selected.value.entry
    : related.value.find((hit) => hit.entry.rootCause)?.entry
)
let version = 0
async function load(page = 1) {
  const request = ++version
  busy.value = true
  try {
    const data = await searchOpsLogs({
      ...active.value,
      to: page > 1 ? result.value?.until : active.value.to,
      pageNo: page,
      pageSize: 20
    })
    if (version !== request) return
    result.value = data
    pageNo.value = page
    failed.value = false
  } catch {
    if (version === request) {
      failed.value = true
      result.value = undefined
    }
  } finally {
    if (version === request) busy.value = false
  }
}
function apply() {
  const traceId = draft.value.traceId?.trim().toLowerCase()
  if (traceId && !/^[a-f0-9]{32}$/.test(traceId)) {
    ElMessage.warning('请输入 32 位完整追踪 ID')
    return
  }
  active.value = {
    ...draft.value,
    category: kind.value,
    traceId,
    from: windowRange.value?.[0]?.getTime(),
    to: windowRange.value?.[1]?.getTime()
  }
  void load()
}
function nextPage(n: number) {
  live.value = false
  void load(n)
}
function changeCategory(key: string) {
  kind.value = key
  draft.value.archive = ''
  apply()
}
function reset() {
  draft.value = { source: 'all' }
  windowRange.value = undefined
  kind.value = ''
  advanced.value = false
  apply()
}
async function download() {
  exporting.value = true
  try {
    const data = await exportOpsLogs({ ...active.value, to: result.value?.until })
    const url = URL.createObjectURL(
      new Blob([JSON.stringify(data.rows, null, 2)], { type: 'application/json;charset=utf-8' })
    )
    const link = document.createElement('a')
    link.href = url
    link.download = 'ops-logs-' + formatDate(Date.now(), 'YYYYMMDD-HHmmss') + '.json'
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 1500)
    ElMessage.success('已导出 ' + data.rows.length + ' 条脱敏日志')
  } finally {
    exporting.value = false
  }
}
async function showDetails(row: LogHit) {
  selected.value = row
  related.value = []
  traceWarning.value = ''
  drawer.value = true
  const id = row.entry.traceId
  tracing.value = !!id
  if (!id) return
  try {
    const page = await searchOpsLogs({ traceId: id, source: 'all', pageSize: 100 })
    if (selected.value !== row) return
    related.value = page.rows.slice().reverse()
    if (page.partial || page.total > page.rows.length) traceWarning.value = '当前只显示部分链路记录'
  } catch {
    if (selected.value === row) traceWarning.value = '读取关联记录失败'
  } finally {
    if (selected.value === row) tracing.value = false
  }
}
let timer: number | undefined
const start = () => {
  if (timer != null) return
  timer = window.setInterval(() => {
    if (live.value && !document.hidden && !busy.value && !drawer.value) void load()
  }, 5000)
}
const stop = () => {
  window.clearInterval(timer)
  timer = undefined
}
onMounted(() => {
  start()
  if (props.initialTrace) {
    advanced.value = true
    draft.value.traceId = props.initialTrace
  } else if (props.filter) {
    advanced.value = true
    kind.value = props.filter.category
    windowRange.value = [new Date(props.filter.from), new Date(props.filter.to)]
  }
  apply()
})
onActivated(start)
onDeactivated(stop)
onBeforeUnmount(stop)
</script>

<style lang="scss" scoped>
.log-panel {
  font-size: 14px;
}
.toolbar h2 {
  margin-right: auto;
}
.toolbar :deep(.el-switch__label) {
  color: var(--el-text-color-primary);
}
.log-panel .el-button + .el-button {
  margin-left: 0;
}
.categories {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin: 18px 0;
}
.categories button {
  border-radius: 9px;
  padding: 8px 14px;
  cursor: pointer;
  background: transparent;
  color: var(--el-text-color-regular);
  border: 1px solid var(--fm-line);
  font: inherit;
}
.categories button[aria-pressed='true'],
.categories button:hover {
  border-color: var(--fm-blue-ink);
  color: var(--fm-blue-ink);
  background: var(--fm-card);
}
.filters {
  display: grid;
  align-items: center;
  gap: 10px;
  grid-template-columns:
    minmax(155px, 1.45fr) minmax(106px, 0.7fr) minmax(130px, 1fr) minmax(135px, 0.8fr)
    auto;
}
.filters .commands {
  justify-content: flex-start;
  gap: 8px;
}
.more {
  grid-column: 1/-1;
  display: grid;
  gap: 10px;
  grid-template-columns: minmax(360px, 1.5fr) minmax(210px, 1fr) minmax(135px, 0.8fr);
}
.more :deep(.el-date-editor) {
  width: 100%;
  min-width: 0;
}
.archive-picker {
  grid-column: 1/-1;
  max-width: 460px;
}
.summary {
  margin: 18px 0 10px;
}
.log-panel :deep(.log-row) {
  cursor: pointer;
}
.clock,
code,
pre {
  font-family: Consolas, monospace;
}
small {
  display: block;
  font-size: 12px;
  line-height: 1.6;
  margin-top: 3px;
  color: var(--el-text-color-regular);
  overflow-wrap: anywhere;
}
.cause {
  color: var(--el-color-danger);
  overflow-wrap: anywhere;
}
.compact-logs {
  display: none;
}
.log-panel .paging {
  margin-top: 16px;
  justify-content: flex-end;
}
.details {
  color: var(--el-text-color-primary);
  font-size: 14px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.details h3 {
  font-size: 16px;
  margin: 16px 0 10px;
}
.details h3:first-child {
  margin: 0 0 12px;
}
.details dl {
  display: grid;
  grid-template-columns: 78px minmax(0, 1fr);
  row-gap: 8px;
}
.details dd {
  margin: 0;
}
.details dt,
.timeline time {
  color: var(--el-text-color-regular);
}
.timeline {
  padding: 0 0 0 16px;
  list-style: none;
}
.timeline li {
  border-left: 2px solid var(--el-border-color);
  padding: 0 0 18px 16px;
  position: relative;
}
.timeline li::before {
  content: '';
  width: 10px;
  height: 10px;
  background: var(--el-color-primary);
  position: absolute;
  left: -6px;
  top: 6px;
  border-radius: 50%;
}
.timeline li:last-child {
  padding-bottom: 0;
}
.timeline .el-tag {
  margin: 0 8px;
}
.details pre {
  white-space: pre-wrap;
  font-size: 12px;
  background: var(--el-fill-color-light);
  padding: 12px;
  border-radius: 8px;
}
@media (max-width: 1260px) {
  .filters {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .more {
    grid-template-columns: 1fr;
  }
  .commands {
    grid-column: 1/-1;
  }
}
@media (max-width: 620px) {
  .log-panel .log-table {
    display: none;
  }
  .compact-logs {
    display: block;
  }
  .compact-logs button {
    background: transparent;
    display: block;
    text-align: left;
    width: 100%;
    border: 0;
    border-top: 1px solid var(--fm-line);
    padding: 12px 0;
    color: inherit;
    font: inherit;
    overflow-wrap: anywhere;
    cursor: pointer;
  }
  .compact-logs time {
    font-size: 12px;
  }
  .compact-logs .row {
    margin-bottom: 6px;
  }
  .log-panel .toolbar .row {
    gap: 6px;
  }
  .log-panel .toolbar .el-button {
    padding: 8px;
  }
  .log-panel .commands {
    justify-content: flex-start;
  }
  .log-panel .commands .el-button.is-link {
    color: var(--fm-blue-ink);
  }
  .filters {
    grid-template-columns: minmax(0, 1fr);
  }
  .categories button {
    padding: 7px 10px;
  }
  .toolbar .row {
    gap: 8px;
  }
  .more {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
