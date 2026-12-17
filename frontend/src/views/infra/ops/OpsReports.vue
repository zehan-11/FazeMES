<template>
  <div class="ops-reports">
    <section class="panel controls">
      <div class="row">
        <div class="kinds" aria-label="报告类型">
          <button
            v-for="item in kinds"
            :key="item.key"
            type="button"
            :aria-pressed="type === item.key"
            :disabled="busy"
            @click="select(item.key)"
          >
            <Icon :icon="item.icon" :size="17" />{{ item.name }}
          </button>
        </div>
        <input ref="picker" type="file" accept=".json,application/json" hidden @change="readFile" />
        <el-button plain :loading="work === 'file'" :disabled="busy" @click="picker?.click()">
          <Icon icon="ep:folder-opened" class="mr-6px" />读取 JSON
        </el-button>
      </div>
      <div class="row options">
        <div v-if="type === 'MONITOR'" class="muted">
          采集当前实例的最新主机、JVM、数据库和服务状态
        </div>
        <div v-else-if="type === 'PERFORMANCE'" class="row">
          <el-radio-group v-model="range" :disabled="busy" size="small" aria-label="报告统计范围">
            <el-radio-button v-for="(label, key) in ranges" :key="key" :value="key">{{
              label
            }}</el-radio-button>
          </el-radio-group>
          <span class="muted">全部接口 · 含优化实测</span>
        </div>
        <div v-else class="row source">
          <el-select
            v-model="diagnosisId"
            :disabled="busy"
            filterable
            placeholder="选择我的故障诊断或恢复核验"
            aria-label="诊断来源"
          >
            <el-option
              v-for="s in sources"
              :key="s.id"
              :value="s.id"
              :label="'记录 #' + s.id + ' · ' + s.title + ' · ' + formatDate(s.at, 'MM-DD HH:mm')"
            />
            <el-option
              v-if="diagnosisId && !sources.some((s) => s.id === diagnosisId)"
              :value="diagnosisId"
              :label="'记录 #' + diagnosisId + ' · 来自运维助手'"
            />
          </el-select>
          <el-button link type="primary" @click="emit('agent')">前往运维助手</el-button>
        </div>
        <el-button
          type="primary"
          :loading="work === 'create'"
          :disabled="busy || (type === 'DIAGNOSIS' && !diagnosisId)"
          @click="create"
        >
          <Icon icon="ep:document-add" class="mr-6px" />生成报告
        </el-button>
      </div>
      <p v-if="type === 'DIAGNOSIS' && !busy && !sources.length && !diagnosisId" class="muted">
        在告警详情点击「AI 诊断」后，可在这里选择诊断记录。
      </p>
      <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />
      <el-alert v-if="inspection" :title="inspection" type="success" show-icon :closable="false" />
    </section>
    <div class="workspace">
      <aside class="panel history">
        <div class="row">
          <h2
            >我的报告 <small>{{ total }}</small></h2
          >
          <el-button link :disabled="busy" aria-label="刷新报告记录" @click="refresh">
            <Icon icon="ep:refresh" :size="17" />
          </el-button>
        </div>
        <div v-if="listError" class="muted">历史记录加载失败，请刷新。</div>
        <p v-else-if="!records.length" class="muted">{{
          work === 'list' ? '正在读取…' : '还没有此类报告'
        }}</p>
        <div class="entries">
          <button
            v-for="r in records"
            :key="r.id"
            type="button"
            :aria-pressed="r.id === id"
            :disabled="busy"
            @click="open(r.id)"
          >
            <span
              ><b>#{{ r.id }} · {{ kindName }}</b>
              <small v-if="r.range">{{ ranges[r.range] }}</small>
              <small v-else-if="r.alertId">告警 #{{ r.alertId }}</small>
            </span>
            <time>{{ formatDate(r.at) }}</time>
          </button>
        </div>
        <el-pagination
          v-if="total > 10"
          small
          layout="prev, pager, next"
          :page-size="10"
          :total="total"
          :current-page="page"
          :pager-count="5"
          :disabled="busy"
          @current-change="changePage"
        />
      </aside>
      <section class="panel viewer" aria-live="polite">
        <el-skeleton
          v-if="work === 'create' || work === 'detail' || work === 'file'"
          :rows="8"
          animated
        />
        <template v-else-if="doc">
          <div class="row heading">
            <div>
              <div class="row title">
                <h2>{{ doc.report.title }}报告{{ id ? ' #' + id : '' }}</h2>
                <el-tag size="small" type="success">{{
                  id ? '历史记录已核验' : '文件校验通过'
                }}</el-tag>
              </div>
              <p class="muted"
                >{{ doc.report.instance }} · {{ formatDate(doc.report.generatedAt) }} · 版本
                {{ doc.report.schemaVersion }}</p
              >
            </div>
            <el-button v-if="id" :disabled="busy" :loading="work === 'download'" @click="download">
              <Icon icon="ep:download" class="mr-6px" />导出 JSON
            </el-button>
            <el-button v-else :disabled="busy" @click="closeFile">关闭文件预览</el-button>
          </div>
          <p v-if="!id" class="file-note"
            >外部文件只读预览 · 摘要一致不代表来源可信。未写入历史或实时数据。</p
          >
          <div class="hash"
            >SHA-256 <code>{{ doc.sha256 }}</code></div
          >
          <OpsReportPreview :key="doc.sha256" :report="doc.report" />
          <div v-if="id && doc.report.diagnosis" class="row links">
            <el-button link type="primary" @click="emit('incident', doc.report.diagnosis.alert.id)"
              >查看关联告警</el-button
            >
            <el-button
              link
              type="primary"
              @click="emit('diagnosis', doc.report.diagnosis.diagnosisId)"
              >查看原诊断</el-button
            >
          </div>
        </template>
        <div v-else class="empty">
          <Icon :icon="error ? 'ep:warning' : 'ep:document-checked'" :size="40" />
          <h2>{{ error ? '未载入报告' : kindName + '报告' }}</h2>
          <p class="muted">{{
            error ? '请检查上方提示后重试。' : '生成新报告或选择历史记录，查看当时的运行数据。'
          }}</p>
          <p class="muted">已有文件可用「读取 JSON」校验，文件上限 1 MiB。</p>
        </div>
      </section>
    </div>
  </div>
</template>

<script setup lang="ts">
import {
  createReport,
  listReports,
  getReport,
  getReportSources,
  downloadReport,
  inspectReport,
  type ReportDocument,
  type ReportEntry,
  type ReportInput,
  type ReportKind,
  type DiagnosisSource
} from '@/api/infra/ops/reports'
import { formatDate } from '@/utils/formatTime'
import OpsReportPreview from './OpsReportPreview.vue'
const props = defineProps<{ initial?: ReportInput; canPerformance: boolean; canAgent: boolean }>()
const emit = defineEmits<{ incident: [id: number]; diagnosis: [id: number]; agent: [] }>()
const all = [
  { key: 'MONITOR', name: '监控快照', icon: 'ep:monitor' },
  { key: 'PERFORMANCE', name: '性能分析', icon: 'ep:data-analysis' },
  { key: 'DIAGNOSIS', name: '故障诊断', icon: 'ep:warning' }
] as const
const kinds = computed(() =>
  all.filter(
    (it) =>
      it.key === 'MONITOR' || (it.key === 'PERFORMANCE' ? props.canPerformance : props.canAgent)
  )
)
const type = ref<ReportKind>(props.initial?.type || 'MONITOR')
const kindName = computed(() => all.find((item) => item.key === type.value)?.name)
const ranges: Record<string, string> = {
  '15m': '15 分钟',
  '30m': '30 分钟',
  '1h': '1 小时',
  '6h': '6 小时'
}
const range = ref(props.initial?.range || '15m')
const diagnosisId = ref(props.initial?.diagnosisId)
const picker = ref<HTMLInputElement>()
const work = ref('')
const busy = computed(() => !!work.value)
const records = shallowRef<ReportEntry[]>([])
const sources = shallowRef<DiagnosisSource[]>([])
const total = ref(0)
const page = ref(1)
const id = ref<number>()
const doc = shallowRef<ReportDocument>()
const error = ref('')
const listError = ref(false)
const inspection = ref('')
function clear() {
  id.value = undefined
  doc.value = undefined
  inspection.value = ''
  error.value = ''
}
async function loadRecords() {
  listError.value = false
  try {
    const result = await listReports(type.value, page.value)
    records.value = result.items
    total.value = result.total
  } catch {
    listError.value = true
    records.value = []
    total.value = 0
  }
}
async function refresh() {
  if (busy.value) return
  work.value = 'list'
  try {
    await loadRecords()
    if (type.value === 'DIAGNOSIS') {
      sources.value = await getReportSources()
      if (!diagnosisId.value) diagnosisId.value = sources.value[0]?.id
    }
  } catch {
    error.value = '诊断来源读取失败，请刷新。'
  } finally {
    work.value = ''
  }
}
async function select(next: ReportKind) {
  if (busy.value || next === type.value) return
  clear()
  type.value = next
  page.value = 1
  total.value = 0
  records.value = []
  await refresh()
}
async function changePage(n: number) {
  if (busy.value) return
  page.value = n
  await refresh()
}
async function open(reportId: number) {
  if (busy.value) return
  clear()
  work.value = 'detail'
  try {
    const saved = await getReport(reportId)
    id.value = saved.id
    doc.value = saved.document
  } catch {
    error.value = '记录无法读取或校验失败，请刷新列表后重试。'
  } finally {
    work.value = ''
  }
}
async function create() {
  if (busy.value) return
  clear()
  work.value = 'create'
  try {
    const input: ReportInput = { type: type.value }
    if (type.value === 'PERFORMANCE') input.range = range.value
    if (type.value === 'DIAGNOSIS') input.diagnosisId = diagnosisId.value
    const saved = await createReport(input)
    doc.value = saved.document
    id.value = saved.id
    page.value = 1
    await loadRecords()
  } catch {
    error.value = '生成失败，请核对最新采样、诊断记录和权限。'
  } finally {
    work.value = ''
  }
}
async function download() {
  if (!id.value || busy.value) return
  work.value = 'download'
  error.value = ''
  try {
    const blob = await downloadReport(id.value)
    if (!(blob instanceof Blob) || !blob.size || !blob.type.startsWith('application/octet-stream'))
      throw new Error()
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = 'ops-report-' + id.value + '.json'
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 10000)
  } catch {
    error.value = '文件导出失败，请重新读取报告。'
  } finally {
    work.value = ''
  }
}
async function readFile() {
  const input = picker.value
  const file = input?.files?.[0]
  if (!input || !file || busy.value) return
  input.value = ''
  clear()
  if (!/\.json$/i.test(file.name) || !file.size || file.size > 1024 * 1024) {
    error.value = '请选择非空、大小不超过 1 MiB 的 JSON 文件'
    return
  }
  work.value = 'file'
  try {
    const result = await inspectReport(file)
    if (!result.valid || !result.document) {
      error.value = result.message
      return
    }
    doc.value = result.document
    inspection.value = result.message
  } catch {
    error.value = '文件读取失败，请检查当前权限和连接。'
  } finally {
    work.value = ''
  }
}
function closeFile() {
  clear()
}
onMounted(refresh)
</script>

<style scoped lang="scss">
.ops-reports {
  display: grid;
  gap: 16px;
  min-width: 0;
  font-size: 14px;
  button:not(.el-button, .btn-prev, .btn-next) {
    color: inherit;
    background: none;
    border: none;
    font: inherit;
    cursor: pointer;
    text-align: left;
    &:disabled {
      cursor: wait;
    }
    &:hover,
    &:focus-visible,
    &[aria-pressed='true'] {
      background: var(--el-fill-color-light);
      color: var(--fm-blue-ink);
    }
  }
  .kinds {
    display: flex;
    gap: 4px;
    flex-wrap: wrap;
  }
  .kinds button {
    display: flex;
    align-items: center;
    gap: 7px;
    border-radius: 7px;
    padding: 9px 14px;
    &[aria-pressed='true'] {
      box-shadow: inset 0 -2px var(--el-color-primary);
      font-weight: 600;
    }
  }
  .options {
    border-top: 1px solid var(--fm-line);
    padding-top: 14px;
    margin-top: 13px;
  }
  .el-alert {
    margin-top: 12px;
  }
  .source {
    flex: 1;
    min-width: 0;
    justify-content: flex-start;
  }
  .source .el-select {
    width: min(370px, 100%);
  }
  .workspace {
    display: grid;
    grid-template-columns: minmax(220px, 24%) minmax(0, 1fr);
    gap: 16px;
    align-items: start;
  }
  .history small {
    font-size: 12px;
    font-weight: 400;
    color: var(--el-text-color-regular);
  }
  .entries {
    max-height: 520px;
    overflow-y: auto;
    scrollbar-width: thin;
    margin-top: 12px;
  }
  .entries button {
    width: 100%;
    padding: 12px 9px;
    border-radius: 7px;
    line-height: 1.6;
    &[aria-pressed='true'] {
      box-shadow: inset 3px 0 var(--el-color-primary);
    }
    span {
      display: flex;
      flex-wrap: wrap;
      justify-content: space-between;
      gap: 4px;
    }
    b {
      font-weight: 500;
    }
    time {
      display: block;
      color: var(--el-text-color-regular);
      font-size: 12px;
      margin-top: 6px;
    }
  }
  .el-pagination {
    justify-content: center;
    margin-top: 8px;
    flex-wrap: wrap;
  }
  .viewer {
    overflow-wrap: anywhere;
  }
  .empty {
    min-height: 330px;
    display: grid;
    gap: 8px;
    place-content: center;
    justify-items: center;
    text-align: center;
  }
  .empty :deep(.iconify) {
    color: var(--fm-blue-ink);
    margin-bottom: 6px;
  }
  .file-note {
    color: var(--fm-blue-ink);
  }
  .hash {
    font-size: 12px;
    display: flex;
    gap: 10px;
    flex-wrap: wrap;
    color: var(--el-text-color-regular);
    margin: 10px 0 18px;
    word-break: break-all;
  }
  .links {
    border-top: 1px solid var(--fm-line);
    padding-top: 14px;
    margin-top: 16px;
    justify-content: flex-start;
  }
}
@media (max-width: 950px) {
  .ops-reports {
    .workspace {
      grid-template-columns: minmax(0, 1fr);
    }
    .viewer {
      grid-row: 1;
    }
    .entries {
      max-height: 260px;
    }
    .entries button {
      width: 50%;
    }
  }
}
@media (max-width: 650px) {
  .ops-reports {
    .kinds {
      gap: 0;
      width: 100%;
      justify-content: space-between;
    }
    .kinds button {
      padding: 9px 6px;
      font-size: 13px;
    }
    .kinds :deep(.iconify) {
      display: none;
    }
    .source {
      flex-basis: 100%;
    }
    .entries button {
      width: 100%;
    }
    .empty {
      min-height: 185px;
    }
    :deep(.el-radio-group) {
      flex-wrap: wrap;
      row-gap: 6px;
    }
  }
}
</style>
