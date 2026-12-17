<template>
  <el-drawer
    v-model="visible"
    append-to-body
    class="ops-alert-drawer"
    size="min(610px, 100vw)"
    :title="'告警详情 #' + id"
    @closed="$emit('close')"
  >
    <el-alert
      v-if="failed"
      type="error"
      :closable="false"
      title="详情读取失败，请检查告警的最新状态。"
    />
    <div v-if="detail && item && evidence" class="report">
      <div class="headline">
        <div
          ><h2>{{ evidence.name }}</h2>
          <p
            >{{ subjects[evidence.subject] || evidence.subject
            }}<template v-if="evidence.subject !== detail.instance">
              · {{ detail.instance }}</template
            ></p
          >
        </div>
        <el-tag
          :type="item.recoveredAt ? 'success' : item.state === 'OPEN' ? 'danger' : 'primary'"
          >{{ states[item.state] }}</el-tag
        >
      </div>
      <div class="values">
        <div
          v-for="(reading, label) in { 触发时: evidence.trigger, 最近检测: evidence.latest }"
          :key="label"
        >
          <span>{{ label }}</span
          ><strong>{{ showValue(evidence.metric, reading.value) }}</strong>
          <small>{{ formatDate(reading.at, 'MM-DD HH:mm:ss') }}</small>
          <small v-if="reading.reason">{{ reasons[reading.reason] || reading.reason }}</small>
          <small v-if="reading.requests"
            >{{ reading.requests }} 次请求 · {{ reading.errors }} 次错误</small
          >
        </div>
      </div>
      <dl>
        <dt>触发条件</dt><dd>{{ condition(evidence.metric, evidence.policy) }}</dd> <dt>恢复条件</dt
        ><dd
          >连续 {{ evidence.policy.recoveries }}
          {{ evidence.policy.minimum ? '个有效分钟' : '次采样' }}正常
          <span v-if="item.state === 'RECOVERING'">
            · 当前 {{ evidence.healthy }}/{{ evidence.policy.recoveries }}</span
          ></dd
        >
        <dt>首次异常</dt><dd>{{ formatDate(item.startedAt) }}</dd> <dt>最近异常</dt
        ><dd>{{ formatDate(item.lastSeenAt) }}</dd> <dt>异常累计</dt
        ><dd
          >{{ item.occurrences }} 次 · 持续
          {{ duration((item.recoveredAt || detail.now) - item.startedAt) }}</dd
        >
        <template v-if="item.acknowledgedAt">
          <dt>管理员确认</dt
          ><dd>用户 #{{ item.acknowledgedBy }} · {{ formatDate(item.acknowledgedAt) }}</dd>
        </template>
        <template v-if="item.recoveredAt"
          ><dt>恢复时间</dt><dd>{{ formatDate(item.recoveredAt) }}</dd></template
        >
        <dt>追踪 ID</dt
        ><dd
          ><code>{{ evidence.traceId }}</code></dd
        >
      </dl>
      <div class="buttons">
        <el-button
          v-if="canDiagnose"
          type="primary"
          :disabled="failed"
          @click="$emit('diagnose', item.id, false)"
          >AI 诊断</el-button
        >
        <el-button
          v-if="!item.acknowledgedAt && !item.recoveredAt"
          :disabled="failed"
          :loading="saving"
          type="primary"
          @click="confirmAlert"
          >确认告警</el-button
        >
        <el-button v-if="canTrace" @click="$emit('trace', evidence.traceId)">关联日志</el-button>
        <el-button
          v-if="canTrace && evidence.trigger.requestTrace"
          @click="$emit('trace', evidence.trigger.requestTrace)"
          >触发分钟最慢请求</el-button
        >
      </div>
      <p v-if="!item.recoveredAt">确认只记录处理人和时间。系统会继续检测，直至满足恢复条件。</p>
      <h3>事件经过</h3>
      <el-timeline>
        <el-timeline-item
          v-for="(step, i) in evidence.steps"
          :key="i"
          :timestamp="formatDate(step.at)"
          :type="
            step.action === '告警恢复'
              ? 'success'
              : step.action === '告警触发' || step.action === '告警复发'
                ? 'danger'
                : 'primary'
          "
        >
          <b>{{ step.action }}</b> · {{ showValue(evidence.metric, step.value) }}
        </el-timeline-item>
      </el-timeline>
      <h3>诊断记录</h3>
      <p v-if="!detail.diagnoses.length">尚无关联诊断</p>
      <p v-for="d in detail.diagnoses" :key="d.id">
        <el-button v-if="canDiagnose" link type="primary" @click="$emit('diagnose', d.id, true)">
          #{{ d.id }} · {{ d.status === 'AI' ? 'AI 分析' : '证据记录' }} · {{ formatDate(d.at) }}
        </el-button>
        <span v-else>{{ formatDate(d.at) }}</span>
      </p>
    </div>
    <el-skeleton v-else-if="!failed" animated :rows="8" />
  </el-drawer>
</template>

<script setup lang="ts">
import { acknowledge, getAlertDetail, type AlertDetail } from '@/api/infra/ops/alerts'
import { ElMessage } from 'element-plus'
import { formatDate } from '@/utils/formatTime'
import { duration } from './format'
import { states, subjects, reasons, showValue, condition } from './alertFormat'

const props = defineProps<{ id: number; now?: number; canTrace: boolean; canDiagnose: boolean }>()
const emit = defineEmits<{
  close: []
  trace: [id: string]
  refresh: []
  diagnose: [id: number, history: boolean]
}>()
const visible = ref(true)
const detail = shallowRef<AlertDetail>()
const item = computed(() => detail.value?.event)
const evidence = computed(() => item.value?.evidence)
const saving = ref(false)
const failed = ref(false)
let serial = 0
async function load() {
  const request = ++serial
  try {
    const data = await getAlertDetail(props.id)
    if (request === serial) {
      detail.value = data
      failed.value = false
    }
  } catch {
    if (request === serial) failed.value = true
  }
}
watch(() => props.now, load, { immediate: true })
async function confirmAlert() {
  saving.value = true
  try {
    await acknowledge(props.id)
    ElMessage.success('已确认，仍在检测故障')
  } finally {
    saving.value = false
    emit('refresh')
    await load()
  }
}
</script>

<style lang="scss" scoped>
.report {
  overflow-wrap: anywhere;
  font-size: 14px;
  color: var(--el-text-color-primary);
  h2,
  h3 {
    margin: 0;
    font-weight: 600;
  }
  h2 {
    font-size: 19px;
  }
  h3 {
    font-size: 16px;
    margin: 24px 0 16px;
  }
  p {
    font-size: 13px;
    color: var(--el-text-color-regular);
    line-height: 1.6;
    margin: 6px 0;
  }
  .headline,
  .buttons {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 10px;
  }
  .headline {
    justify-content: space-between;
  }
  .buttons .el-button {
    margin: 0;
  }
  .values {
    display: grid;
    grid-template-columns: 1fr 1fr;
    gap: 10px;
    margin: 16px 0;
  }
  .values > div {
    border-radius: 10px;
    border: 1px solid var(--el-border-color);
    padding: 14px;
  }
  strong,
  small {
    display: block;
    margin-top: 5px;
  }
  strong {
    font-size: 22px;
  }
  dl {
    display: grid;
    grid-template-columns: 80px minmax(0, 1fr);
    gap: 10px;
    margin: 18px 0;
    line-height: 1.6;
  }
  dt,
  small,
  .values span {
    color: var(--el-text-color-regular);
  }
  dd {
    margin: 0;
  }
  .el-timeline {
    padding-left: 5px;
  }
}
</style>
