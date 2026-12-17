<template>
  <section class="ops-agent" aria-label="运维助手">
    <div class="panel workspace">
      <header class="row">
        <div class="identity">
          <Icon icon="ep:chat-dot-round" :size="22" />
          <h2>智能运维助手</h2>
          <el-tag size="small" type="info" effect="plain">只读</el-tag>
        </div>
        <el-button text :disabled="busy" @click="reset"
          ><Icon icon="ep:plus" class="mr-6px" />新对话</el-button
        >
      </header>
      <div ref="conversation" class="conversation" aria-live="polite">
        <div v-if="!turns.length && !busy" class="welcome">
          <h3>现在想排查什么？</h3>
          <p class="muted">可以从当前指标开始，也可以输入告警编号，追踪一次具体故障。</p>
          <div class="examples">
            <button
              v-for="example in examples"
              :key="example.title"
              type="button"
              @click="ask(example.text)"
            >
              <Icon :icon="example.icon" :size="20" />
              <span
                ><b>{{ example.title }}</b
                ><small>{{ example.text }}</small></span
              >
            </button>
          </div>
        </div>
        <article v-for="turn in turns" :key="turn.answer.id" class="turn">
          <p v-if="turn.prompt" class="user-bubble">{{ turn.prompt }}</p>
          <div class="row answer-head">
            <h3>
              {{ turn.answer.evidence.title }}
              <el-tag
                v-if="turn.answer.evidence.severity !== 'INFO'"
                :type="turn.answer.evidence.severity === 'CRITICAL' ? 'danger' : 'warning'"
                size="small"
              >
                {{ turn.answer.evidence.severity === 'CRITICAL' ? '严重' : '警告' }}
              </el-tag>
            </h3>
            <span class="muted"
              >#{{ turn.answer.id }} ·
              {{ formatDate(turn.answer.evidence.at, 'MM-DD HH:mm:ss') }}</span
            >
          </div>
          <div v-if="turn.saved" class="history-note">历史快照 · 追问时会重新读取数据</div>
          <p class="conclusion">{{ turn.answer.evidence.summary }}</p>
          <div v-if="turn.answer.evidence.verification" class="verification">
            <Icon icon="ep:info-filled" :size="17" />
            <span>{{ turn.answer.evidence.verification }}</span>
          </div>
          <details
            v-if="turn.answer.evidence.facts.length"
            class="evidence"
            :open="turn.answer.evidence.facts.length <= 5"
          >
            <summary>诊断依据 · {{ turn.answer.evidence.facts.length }} 项</summary>
            <button
              v-for="fact in turn.answer.evidence.facts"
              :key="fact.ref"
              type="button"
              class="fact"
              @click="link(turn.answer, fact.ref)"
            >
              <strong>{{ fact.ref }}</strong>
              <span
                ><b>{{ fact.label }}</b
                >　{{ fact.text }}
                <small
                  >{{ formatDate(fact.at, 'MM-DD HH:mm:ss') }} ·
                  {{ destinations[fact.destination] }}</small
                ></span
              >
              <Icon icon="ep:arrow-right" />
            </button>
          </details>
          <div v-if="turn.answer.result.status === 'AI'" class="model">
            <Icon icon="ep:magic-stick" :size="16" />
            <span>本地 AI 排查建议 · {{ turn.answer.result.model }}</span>
          </div>
          <el-alert
            v-else
            class="fallback"
            :closable="false"
            type="warning"
            show-icon
            :title="fallback[turn.answer.result.status]"
          />
          <div
            v-for="(item, n) in turn.answer.result.checks"
            :key="item.possibility"
            class="hypothesis"
          >
            <b>{{ n + 1 }}. {{ item.possibility }}</b>
            <button
              type="button"
              class="reference"
              :aria-label="'查看依据 ' + item.ref"
              @click="link(turn.answer, item.ref)"
              >{{ item.ref }}</button
            >
            <p>{{ item.action }}</p>
          </div>
          <p v-if="turn.answer.result.question" class="follow-question"
            >待核实 · {{ turn.answer.result.question }}</p
          >
          <div v-if="turn.answer.evidence.tools.length" class="row turn-footer">
            <details class="tools">
              <summary>查询工具 · {{ turn.answer.evidence.tools.length }} 项</summary>
              <span v-for="tool in turn.answer.evidence.tools" :key="tool">{{
                tools[tool] || tool
              }}</span>
              <p v-if="turn.answer.result.model"
                >{{ turn.answer.result.model }} · 输入 {{ turn.answer.result.inputTokens }} / 输出
                {{ turn.answer.result.outputTokens }} tokens</p
              >
            </details>
            <el-button
              v-if="
                canReport &&
                turn.answer.evidence.plan.incident &&
                ['INCIDENT', 'RECOVERY'].includes(turn.answer.evidence.plan.intent)
              "
              type="primary"
              link
              :disabled="busy"
              @click="emit('report', turn.answer.id)"
              >故障报告</el-button
            >
            <el-button
              v-if="turn.answer.evidence.plan.incident"
              type="primary"
              link
              :disabled="busy"
              @click="
                ask(
                  '告警 #' + turn.answer.evidence.plan.incident + ' 恢复了吗？',
                  turn.answer.evidence.plan.incident
                )
              "
              >重新验证恢复</el-button
            >
          </div>
        </article>
        <p v-if="busy" role="status" class="thinking"
          ><Icon icon="ep:loading" class="is-loading" /> {{ working }}</p
        >
      </div>
      <div class="composer">
        <el-alert v-if="failure" :title="failure" type="error" :closable="false" />
        <el-input
          v-model="draft"
          type="textarea"
          maxlength="280"
          :autosize="{ minRows: 2, maxRows: 4 }"
          resize="none"
          placeholder="输入运维问题，例如「最近半小时哪个接口最慢？」"
          aria-label="运维问题"
          @keydown="onKey"
        />
        <div class="row send-row">
          <span class="muted"
            ><span class="shortcuts">Enter 发送 · Shift + Enter 换行，</span>请勿输入凭据</span
          >
          <el-button type="primary" :loading="busy" :disabled="!draft.trim()" @click="ask(draft)"
            >发送<Icon icon="ep:promotion" class="ml-6px"
          /></el-button>
        </div>
      </div>
    </div>
    <aside class="panel records">
      <div class="row">
        <h2>我的诊断记录</h2>
        <el-button link :disabled="busy" @click="refresh" aria-label="刷新诊断记录"
          ><Icon icon="ep:refresh" :size="18"
        /></el-button>
      </div>
      <p class="muted">{{
        historyError
          ? '读取记录失败，请重试'
          : entries.length
            ? '最近 20 条 · 点击查看当时的依据'
            : '还没有诊断记录'
      }}</p>
      <div class="recent">
        <button
          v-for="row in entries"
          :key="row.id"
          type="button"
          :aria-pressed="last?.id === row.id"
          :disabled="busy"
          @click="history(row.id)"
        >
          <b>{{ row.title }}</b>
          <small
            >{{ formatDate(row.at, 'MM-DD HH:mm') }} ·
            {{ row.status === 'AI' ? 'AI 分析' : '证据记录' }}</small
          >
        </button>
      </div>
    </aside>
  </section>
</template>

<script setup lang="ts">
import {
  askOps,
  recentOps,
  readDiagnosis,
  type AgentAnswer,
  type AgentEntry,
  type EvidenceLink
} from '@/api/infra/ops/agent'
import { formatDate } from '@/utils/formatTime'

const props = defineProps<{ task?: { id: number; history: boolean }; canReport: boolean }>()
const emit = defineEmits<{ evidence: [fact: EvidenceLink, at: number]; report: [id: number] }>()
const examples = [
  { icon: 'ep:monitor', title: '运行概览', text: '目前系统运行情况怎么样？' },
  { icon: 'ep:timer', title: '接口分析', text: '最近半小时哪个接口最慢？' },
  { icon: 'ep:warning', title: '故障诊断', text: '上一次 Redis 演练实例为什么连接失败？' },
  { icon: 'ep:data-line', title: '资源变化', text: '最近 1 小时磁盘使用率趋势如何？' }
]
const destinations = {
  alerts: '查看告警',
  services: '服务状态',
  database: '数据库与缓存',
  logs: '关联日志',
  metric: '监控曲线',
  performance: '接口性能'
}
const tools: Record<string, string> = {
  getSystemStatus: '系统快照',
  getMetricHistory: '历史曲线',
  getServiceStatus: '服务探测',
  getDatabaseStatus: '数据库状态',
  getSlowApis: '接口排名',
  getApiPerformance: '接口详情',
  getActiveAlerts: '活动告警',
  getAlertDetail: '事件详情',
  checkRecovery: '恢复验证',
  getTraceDetail: '链路追踪',
  searchLogs: '分类日志'
}
const fallback = {
  MODEL_UNAVAILABLE: '本地模型不可用，AI 分析未完成。以下为规则建议。',
  INVALID_OUTPUT: '模型输出未通过证据校验，AI 分析未完成。以下为规则建议。',
  NO_EVIDENCE: '没有足够的匹配证据，未进行 AI 分析。'
}
const turns = shallowRef<{ answer: AgentAnswer; prompt?: string; saved?: boolean }[]>([])
const last = computed(() => turns.value[turns.value.length - 1]?.answer)
const entries = shallowRef<AgentEntry[]>([])
const conversation = ref<HTMLElement>()
const draft = ref('')
const busy = ref(false)
const working = ref('')
const failure = ref('')
const historyError = ref(false)
function reset() {
  turns.value = []
  draft.value = ''
  failure.value = ''
}
function link(answer: AgentAnswer, ref: string) {
  const fact = answer.evidence.facts.find((f) => f.ref === ref)
  if (fact) emit('evidence', fact, answer.evidence.at)
}
async function refresh() {
  try {
    entries.value = await recentOps()
    historyError.value = false
  } catch {
    historyError.value = true
  }
}
function scroll() {
  nextTick(() => {
    const node = conversation.value
    if (!node) return
    const target = node.querySelector<HTMLElement>('.turn:last-of-type')
    node.scrollTop = busy.value ? node.scrollHeight : target?.offsetTop || 0
  })
}
async function history(id: number) {
  if (busy.value) return
  busy.value = true
  working.value = '读取诊断记录…'
  failure.value = ''
  try {
    const answer = await readDiagnosis(id)
    turns.value = [{ answer, saved: true }]
  } catch {
    failure.value = '无法读取记录，请确认所属用户和实例。'
  } finally {
    busy.value = false
    scroll()
    if (pending.value) runTask()
  }
}
async function ask(text: string, alertId?: number) {
  const prompt = text.trim().replace(/[\r\n]+/g, ' ')
  if (busy.value || !prompt) return
  if (
    /密码|口令|密钥|passwd|password|token|cookie|bearer|secret|api.?key|authorization|https?:\/\//i.test(
      prompt
    )
  ) {
    failure.value = '请移除网址或凭据信息后再提问。'
    return
  }
  busy.value = true
  working.value = '正在核对运维数据并请求本地模型…'
  failure.value = ''
  scroll()
  try {
    const answer = await askOps(prompt, alertId, alertId ? undefined : last.value?.id)
    turns.value = [...turns.value.slice(-9), { answer, prompt }]
    if (text === draft.value) draft.value = ''
    void refresh()
  } catch {
    failure.value = '查询未完成，请核对编号、时间范围和登录状态，稍后重试。'
  } finally {
    busy.value = false
    scroll()
    if (pending.value) runTask()
  }
}
function onKey(e: KeyboardEvent) {
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault()
    void ask(draft.value)
  }
}
const pending = shallowRef<typeof props.task>()
function runTask() {
  const task = pending.value
  if (!task || busy.value) return
  pending.value = undefined
  reset()
  if (task.history) void history(task.id)
  else void ask('诊断告警 #' + task.id, task.id)
}
watch(
  () => props.task,
  (task) => {
    pending.value = task
    runTask()
  },
  { immediate: true }
)
onMounted(refresh)
</script>
<style scoped lang="scss">
.ops-agent {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(225px, 26%);
  align-items: start;
  gap: 16px;
  font-size: 14px;
  line-height: 1.6;
  overflow-wrap: anywhere;
  button:not(.el-button) {
    color: inherit;
    border: none;
    font: inherit;
    text-align: left;
    background: transparent;
    cursor: pointer;
    border-radius: 8px;
    &:hover,
    &:focus-visible,
    &[aria-pressed='true'] {
      background: var(--el-fill-color-light);
    }
  }
  small {
    display: block;
    color: var(--el-text-color-regular);
    font-size: 12px;
    margin-top: 4px;
  }
  summary {
    cursor: pointer;
    color: var(--fm-blue-ink);
    font-size: 13px;
  }
}
.workspace header,
.records > .row {
  min-height: 34px;
}
.identity,
.thinking,
.model,
.verification {
  display: flex;
  gap: 8px;
  align-items: center;
  :deep(.iconify) {
    flex-shrink: 0;
  }
}
.identity > :deep(.iconify),
.examples :deep(.iconify),
.model,
.thinking {
  color: var(--fm-blue-ink);
}
.conversation {
  position: relative;
  height: clamp(345px, calc(100vh - 465px), 690px);
  overflow-y: auto;
  scrollbar-width: thin;
  padding-right: 6px;
  margin: 10px 0 16px;
  border-top: 1px solid var(--fm-line);
}
.welcome {
  max-width: 720px;
  margin: 0 auto;
  padding: clamp(16px, 5vh, 54px) 6px 10px;
  h3 {
    font-size: 22px;
  }
  p {
    margin: 6px 0 21px;
  }
}
.examples {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  button:not(.el-button) {
    display: flex;
    align-items: flex-start;
    gap: 12px;
    padding: 16px;
    border: 1px solid var(--fm-line);
    background: var(--el-fill-color-extra-light);
    &:hover {
      border-color: var(--el-color-primary);
    }
  }
  :deep(.iconify) {
    flex-shrink: 0;
    margin-top: 2px;
  }
}
.turn {
  padding: 12px 0 8px;
  & + .turn {
    margin-top: 16px;
    border-top: 1px solid var(--fm-line);
  }
  h3 {
    font-size: 17px;
  }
  .conclusion {
    font-size: 15px;
    line-height: 1.8;
    margin: 8px 0;
  }
}
.user-bubble {
  max-width: 92%;
  width: fit-content;
  padding: 8px 15px;
  border-radius: 12px 12px 3px 12px;
  margin: 0 0 18px auto;
  color: var(--el-color-white);
  background: var(--el-color-primary);
}
.verification {
  align-items: flex-start;
  padding: 10px 12px;
  border-left: 3px solid var(--el-color-primary);
  background: var(--el-fill-color-light);
  :deep(.iconify) {
    margin-top: 3px;
  }
}
.history-note {
  color: var(--el-text-color-regular);
  font-size: 13px;
  margin-top: 4px;
}
.evidence,
.model,
.fallback {
  margin: 14px 0 8px;
}
.evidence .fact:not(.el-button) {
  width: 100%;
  display: grid;
  grid-template-columns: 32px minmax(0, 1fr) 18px;
  gap: 6px;
  align-items: center;
  padding: 9px 5px;
  border-bottom: 1px solid var(--fm-line);
  font-size: 13px;
  strong,
  :deep(.iconify) {
    color: var(--fm-blue-ink);
  }
}
.hypothesis {
  margin: 10px 0;
  p {
    margin: 2px 0;
    color: var(--el-text-color-regular);
  }
  .reference:not(.el-button) {
    color: var(--fm-blue-ink);
    padding: 0 7px;
    margin-left: 6px;
    background: var(--el-fill-color-light);
    font-size: 12px;
  }
}
.follow-question {
  font-size: 13px;
}
.turn-footer {
  border-top: 1px dashed var(--fm-line);
  padding-top: 10px;
}
.tools {
  font-size: 12px;
  span {
    display: inline-block;
    padding: 2px 6px;
    margin: 6px 5px 0 0;
    border: 1px solid var(--fm-line);
    border-radius: 4px;
  }
}
.composer {
  :deep(.el-textarea__inner) {
    padding: 11px 14px;
    line-height: 1.6;
  }
  .send-row {
    margin-top: 9px;
  }
  .el-alert {
    margin-bottom: 8px;
  }
}
.recent {
  max-height: clamp(415px, calc(100vh - 388px), 790px);
  overflow-y: auto;
  scrollbar-width: thin;
  button {
    width: 100%;
    padding: 12px 10px;
  }
  b {
    font-weight: 500;
  }
  button[aria-pressed='true'] {
    box-shadow: inset 3px 0 var(--el-color-primary);
  }
}
@media (max-width: 1080px) {
  .ops-agent {
    grid-template-columns: minmax(0, 1fr);
  }
  .recent {
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    max-height: 230px;
  }
}
@media (max-width: 650px) {
  .examples,
  .recent {
    grid-template-columns: 1fr;
  }
  .welcome {
    padding: 15px 0 0;
    h3 {
      font-size: 18px;
    }
    p {
      margin-bottom: 10px;
    }
  }
  .examples {
    gap: 7px;
    button:not(.el-button) {
      padding: 9px 12px;
    }
  }
  .conversation {
    height: clamp(342px, 50vh, 550px);
    padding-right: 0;
  }
  .ops-agent .composer .send-row {
    justify-content: flex-start;
    .muted {
      order: 1;
      font-size: 12px;
    }
    .shortcuts {
      display: none;
    }
  }
  .ops-agent .answer-head {
    gap: 2px;
  }
}
</style>
