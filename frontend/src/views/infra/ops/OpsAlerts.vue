<template>
  <section class="panel ops-alerts" aria-label="告警中心">
    <div class="row">
      <div>
        <h2>告警事件</h2>
        <p class="muted">
          {{
            current
              ? '未恢复 ' + current.active + ' 条，其中严重 ' + current.critical + ' 条'
              : '正在读取告警'
          }}
          <span v-if="current?.evaluatedAt">
            · 最近检测 {{ formatDate(current.evaluatedAt, 'HH:mm:ss') }}</span
          >
        </p>
      </div>
      <div class="row controls">
        <el-radio-group v-model="mode" aria-label="查看范围">
          <el-radio-button value="active">进行中</el-radio-button>
          <el-radio-button value="history">已恢复</el-radio-button>
          <el-radio-button v-if="configure" value="rules">告警规则</el-radio-button>
        </el-radio-group>
        <el-button v-if="mode !== 'rules'" @click="$emit('refresh')"
          ><Icon icon="ep:refresh" class="mr-6px" />刷新</el-button
        >
      </div>
    </div>
    <el-alert
      v-if="failed || readFailed"
      type="error"
      :closable="false"
      title="读取告警失败，当前记录可能已过期。"
      show-icon
    />
    <el-alert
      v-else-if="current && (!current.evaluatedAt || current.now - current.evaluatedAt > 15000)"
      type="warning"
      title="检测进度已落后，请检查后台告警任务。"
      :closable="false"
      show-icon
    />
    <OpsAlertRules v-if="mode === 'rules' && configure" :active="current?.items || []" />
    <template v-else-if="display">
      <div class="list-top row">
        <span class="muted">{{
          mode === 'active' ? '确认后仍会检测，连续正常后自动恢复' : '保留触发、确认与恢复记录'
        }}</span>
        <span class="muted">共 {{ total }} 条</span>
      </div>
      <el-empty
        v-if="!display.items.length"
        :description="mode === 'active' ? '暂无进行中的告警' : '暂无恢复记录'"
        :image-size="86"
      />
      <button
        v-for="item in display.items"
        :key="item.id"
        type="button"
        class="incident"
        :class="{ resolved: item.recoveredAt, severe: item.severity === 'CRITICAL' }"
        @click="selected = item.id"
      >
        <span class="intro">
          <span
            ><b>#{{ item.id }} · {{ item.evidence.name }}</b>
            <el-tag
              :type="item.severity === 'CRITICAL' ? 'danger' : 'warning'"
              size="small"
              effect="plain"
              >{{ item.severity === 'CRITICAL' ? '严重' : '警告' }}</el-tag
            ></span
          >
          <small>{{ subjects[item.evidence.subject] || item.evidence.subject }}</small>
        </span>
        <span>
          <b v-if="item.evidence.metric === 'service'"
            >触发时{{ reasons[item.evidence.trigger.reason || ''] || '检查失败' }}</b
          >
          <b v-else>触发值 {{ showValue(item.evidence.metric, item.evidence.trigger.value) }}</b>
          <small>{{ condition(item.evidence.metric, item.evidence.policy) }}</small>
        </span>
        <span>
          <b>{{ formatDate(item.startedAt, 'MM-DD HH:mm:ss') }}</b>
          <small
            >异常 {{ item.occurrences }} 次 · 持续
            {{ duration((item.recoveredAt || display.now) - item.startedAt) }}</small
          >
        </span>
        <span class="status">
          <el-tag
            :type="item.recoveredAt ? 'success' : item.state === 'OPEN' ? 'danger' : 'primary'"
          >
            {{ states[item.state]
            }}{{
              item.state === 'RECOVERING'
                ? ' ' + item.evidence.healthy + '/' + item.evidence.policy.recoveries
                : ''
            }}
          </el-tag>
          <small v-if="item.recoveredAt">{{
            formatDate(item.recoveredAt, 'MM-DD HH:mm:ss')
          }}</small>
        </span>
        <span class="action">详情 <Icon icon="ep:arrow-right" /></span>
      </button>
      <el-pagination
        v-if="total > 20"
        v-model:current-page="page"
        class="paging"
        size="small"
        background
        layout="prev, pager, next"
        :total="total"
        :page-size="20"
        :pager-count="5"
      />
    </template>
    <el-skeleton v-else animated :rows="4" />
    <OpsAlertDetail
      v-if="selected"
      :key="selected"
      :id="selected"
      :now="current?.now"
      :can-diagnose="canDiagnose"
      @diagnose="diagnose"
      :can-trace="canTrace"
      @close="selected = 0"
      @trace="$emit('trace', $event)"
      @refresh="$emit('refresh')"
    />
  </section>
</template>

<script setup lang="ts">
import { getAlerts, type AlertPage } from '@/api/infra/ops/alerts'
import { formatDate } from '@/utils/formatTime'
import { checkPermi } from '@/utils/permission'
import { duration } from './format'
import { states, subjects, reasons, showValue, condition } from './alertFormat'
import OpsAlertDetail from './OpsAlertDetail.vue'
import OpsAlertRules from './OpsAlertRules.vue'

const props = defineProps<{
  current?: AlertPage
  failed: boolean
  canTrace: boolean
  canDiagnose: boolean
  initialId?: number
}>()
const emit = defineEmits<{
  trace: [id: string]
  refresh: []
  diagnose: [id: number, history: boolean]
}>()
const diagnose = (id: number, history: boolean) => emit('diagnose', id, history)
const configure = computed(() => checkPermi(['infra:ops:rule']))
const mode = ref('active')
const page = ref(1)
const selected = ref(props.initialId || 0)
const readFailed = ref(false)
const result = shallowRef<AlertPage>()
const display = computed(() =>
  mode.value === 'active' && page.value === 1 ? props.current : result.value
)
const total = computed(
  () => (mode.value === 'active' ? display.value?.active : display.value?.recovered) || 0
)
watch(mode, () => {
  page.value = 1
})
watch([mode, page], () => {
  result.value = undefined
})
watch([mode, page, () => props.current?.now], async (_, __, onCleanup) => {
  readFailed.value = false
  if (mode.value === 'rules' || (mode.value === 'active' && page.value === 1)) return
  let cancelled = false
  onCleanup(() => (cancelled = true))
  try {
    const data = await getAlerts(mode.value === 'history', page.value)
    if (cancelled) return
    result.value = data
    if (!data.items.length && page.value > 1) page.value--
  } catch {
    if (!cancelled) readFailed.value = true
  }
})
</script>

<style scoped lang="scss">
.ops-alerts {
  font-size: 14px;
  p {
    margin: 6px 0 0;
  }
  .el-alert {
    margin-top: 12px;
  }
}
.list-top {
  margin: 22px 0 10px;
}
.incident {
  position: relative;
  display: grid;
  align-items: center;
  grid-template-columns: minmax(0, 1.4fr) minmax(0, 1.3fr) minmax(0, 1fr) 108px 60px;
  gap: 16px;
  width: 100%;
  padding: 20px 8px 20px 18px;
  background: transparent;
  color: inherit;
  border: none;
  border-top: 1px solid var(--fm-line);
  text-align: left;
  font: inherit;
  overflow-wrap: anywhere;
  cursor: pointer;
  &:hover,
  &:focus-visible {
    background: var(--el-fill-color-light);
  }
  &::before {
    content: '';
    border-radius: 3px;
    background: var(--el-color-warning);
    width: 3px;
    position: absolute;
    inset: 20px auto 20px 0;
  }
  &.severe::before {
    background: var(--el-color-danger);
  }
  &.resolved::before {
    background: var(--el-color-success);
  }
  b {
    font-weight: 600;
  }
  small {
    display: block;
    margin-top: 6px;
    color: var(--el-text-color-regular);
    font-size: 13px;
  }
  .intro > span,
  .action {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 6px;
  }
  .action {
    color: var(--fm-blue-ink);
  }
}
.paging {
  margin: 14px 0 0;
  justify-content: flex-end;
}
@media (max-width: 1100px) {
  .incident {
    grid-template-columns: 1fr 1fr;
    gap: 12px;
    .action {
      display: none;
    }
  }
}
@media (max-width: 620px) {
  .incident {
    grid-template-columns: 1fr;
    .status {
      display: flex;
      gap: 10px;
      align-items: center;
    }
  }
  .controls {
    width: 100%;
  }
  .controls :deep(.el-radio-button__inner) {
    padding: 8px 10px;
  }
}
</style>
