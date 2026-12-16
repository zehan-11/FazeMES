<template>
  <section class="rules">
    <p class="muted">每条规则独立判断。修改仅对之后的采样生效，存在未恢复事件时暂停编辑该规则。</p>
    <el-skeleton v-if="!rules && !failed" animated :rows="6" />
    <el-button v-if="failed" @click="load">重试读取规则</el-button>
    <div v-for="rule in rules" :key="rule.id" class="rule">
      <span class="name">
        <el-tag size="small" effect="plain" :type="rule.severity === 'WARN' ? 'warning' : 'danger'">
          {{ rule.severity === 'WARN' ? '警告' : '严重' }}
        </el-tag>
        <b>{{ rule.name }}</b>
      </span>
      <span>{{ condition(rule.metric, rule.policy) }}</span>
      <span class="muted"
        >连续 {{ rule.policy.recoveries }}
        {{ rule.policy.minimum ? '个有效分钟' : '次' }}正常后恢复</span
      >
      <el-button link type="primary" :disabled="locked(rule)" @click="edit(rule)">{{
        locked(rule) ? '暂不可改' : '配置'
      }}</el-button>
    </div>
    <el-dialog v-model="visible" width="min(460px, 94vw)" :title="selected?.name" append-to-body>
      <el-form
        v-if="selected && draft"
        label-position="left"
        label-width="150px"
        class="ops-policy"
      >
        <el-form-item
          v-if="!['service', 'deadlocked'].includes(selected.metric)"
          :label="selected.metric === 'p95' ? '阈值（ms）' : '阈值（%）'"
        >
          <el-input-number
            v-model="draft.threshold"
            :min="0.01"
            :max="selected.metric === 'p95' ? 60000 : 100"
            :precision="2"
          />
        </el-form-item>
        <el-form-item
          v-if="!selected.policy.minimum && !['service', 'deadlocked'].includes(selected.metric)"
          label="持续时间（秒）"
        >
          <el-input-number v-model="draft.seconds" :min="0" :max="3600" :precision="0" />
        </el-form-item>
        <el-form-item v-if="selected.policy.minimum" label="每分钟最少请求">
          <el-input-number v-model="draft.minimum" :min="1" :max="100000" :precision="0" />
        </el-form-item>
        <el-form-item :label="selected.policy.minimum ? '连续异常分钟数' : '连续异常次数'">
          <el-input-number v-model="draft.failures" :min="1" :max="60" :precision="0" />
        </el-form-item>
        <el-form-item :label="selected.policy.minimum ? '连续正常分钟数' : '连续正常次数'">
          <el-input-number v-model="draft.recoveries" :min="2" :max="60" :precision="0" />
        </el-form-item>
        <p v-if="selected.policy.minimum"
          >按接口和完整分钟独立判断，低于最少请求数的分钟不作为恢复依据。</p
        >
        <p v-else-if="draft.seconds">持续时间和连续异常次数需同时满足。</p>
        <el-alert
          v-if="locked(selected)"
          title="已产生告警，恢复前无法修改。"
          type="warning"
          :closable="false"
        />
      </el-form>
      <template #footer>
        <el-button @click="visible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="saving"
          :disabled="!selected || locked(selected) || !valid"
          @click="save"
          >保存规则</el-button
        >
      </template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { ElMessage } from 'element-plus'
import {
  getRules,
  setRule,
  type AlertEvent,
  type AlertRule,
  type Policy
} from '@/api/infra/ops/alerts'
import { condition } from './alertFormat'

const props = defineProps<{ active: AlertEvent[] }>()
const rules = shallowRef<AlertRule[]>()
const selected = shallowRef<AlertRule>()
const draft = ref<Policy>()
const visible = ref(false)
const saving = ref(false)
const failed = ref(false)
const locked = (rule: AlertRule) => props.active.some((item) => item.ruleId === rule.id)
const valid = computed(() => draft.value && Object.values(draft.value).every(Number.isFinite))
async function load() {
  failed.value = false
  try {
    rules.value = await getRules()
  } catch {
    failed.value = true
  }
}
function edit(rule: AlertRule) {
  selected.value = rule
  draft.value = { ...rule.policy }
  visible.value = true
}
async function save() {
  if (!selected.value || !draft.value || !valid.value) return
  saving.value = true
  try {
    await setRule(selected.value.id, draft.value)
    visible.value = false
    ElMessage.success('告警规则已保存')
    await load()
  } finally {
    saving.value = false
  }
}
onMounted(load)
</script>

<style scoped lang="scss">
.rules {
  margin-top: 20px;
}
.rule {
  border-top: 1px solid var(--fm-line);
  padding: 15px 2px;
  display: grid;
  grid-template-columns: minmax(195px, 1fr) minmax(0, 1.55fr) minmax(0, 0.95fr) 80px;
  gap: 12px;
  align-items: center;
  .name {
    display: flex;
    gap: 10px;
    align-items: center;
  }
}
@media (max-width: 1000px) {
  .rule {
    grid-template-columns: 1fr 88px;
    gap: 6px;
  }
  .rule > span {
    grid-column: 1;
  }
  .rule > button {
    grid-row: 1;
    grid-column: 2;
  }
}
@media (max-width: 430px) {
  .ops-policy :deep(.el-form-item) {
    display: block;
  }
  .ops-policy :deep(.el-form-item__content) {
    margin-left: 0 !important;
  }
}
</style>
