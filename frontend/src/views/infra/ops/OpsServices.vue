<template>
  <section class="panel services">
    <div class="row">
      <h2>服务状态</h2>
      <el-button v-if="compact" type="primary" link @click="$emit('details')"
        >查看详情 <Icon icon="ep:arrow-right"
      /></el-button>
      <span v-else class="muted">独立探测 · 每 5 秒检查，最多展示最近 60 次</span>
    </div>
    <p v-if="!services.length">尚无已注册的服务</p>
    <div v-for="target in active" :key="target.key" class="service-line">
      <div class="row">
        <b>{{ target.name }}</b>
        <span class="muted">{{ target.type }} · {{ target.checks[0]?.latencyMs ?? '—' }} ms</span>
        <span :class="fresh ? target.status : 'UNKNOWN'">{{
          fresh ? labels[target.status] : '已暂停'
        }}</span>
      </div>
      <div class="strip" :aria-label="target.name + ' 最近检查结果，左早右晚'">
        <i
          v-for="point in target.checks.slice().reverse()"
          :key="point.checkedAt"
          :class="point.status"
          :title="
            formatDate(point.checkedAt) +
            ' · ' +
            reason(point.reason) +
            ' · ' +
            (point.latencyMs ?? '—') +
            ' ms'
          "
        ></i>
      </div>
      <div v-if="!compact" class="row muted">
        <span v-if="target.checks.length"
          >最近检查 {{ formatDate(target.checks[0].checkedAt) }} ·
          {{ reason(target.checks[0].reason) }}</span
        >
        <span v-else>等待首次检查</span>
        <span v-if="lastError(target)" class="DOWN">最近异常 {{ lastError(target) }}</span>
      </div>
    </div>
    <p class="muted key"
      ><span class="UP">正常</span><span class="DOWN">不可用</span>从左至右，旧 → 新</p
    >
    <p v-if="pending.length" class="muted">未接入 · {{ pending.join('、') }}</p>
    <template v-if="!compact">
      <div class="row record-title">
        <h2>检查记录</h2>
        <el-select v-model="filter" style="width: 160px" aria-label="筛选服务">
          <el-option label="全部服务" value="" />
          <el-option v-for="s in active" :key="s.key" :label="s.name" :value="s.key" />
        </el-select>
        <el-checkbox v-model="failOnly">只看异常</el-checkbox>
      </div>
      <el-table :data="records" max-height="380" empty-text="没有匹配的检查记录">
        <el-table-column label="检查时间" min-width="176"
          ><template #default="{ row }">{{ formatDate(row.checkedAt) }}</template></el-table-column
        >
        <el-table-column prop="name" label="服务" min-width="105" />
        <el-table-column label="结果" min-width="95"
          ><template #default="{ row }"
            ><span :class="row.status">{{
              row.status === 'UP' ? '正常' : '不可用'
            }}</span></template
          ></el-table-column
        >
        <el-table-column prop="latencyMs" label="耗时 (ms)" min-width="110" sortable />
        <el-table-column label="详情" min-width="144"
          ><template #default="{ row }">{{ reason(row.reason) }}</template></el-table-column
        >
      </el-table>
      <p class="muted"
        >Web 前端检查端口连通性，后端校验 HTTP 响应和租户。MySQL 耗时包含客户端启动，Redis
        使用认证后 PING。</p
      >
    </template>
  </section>
</template>

<script setup lang="ts">
import type { OpsService } from '@/api/infra/ops'
import { formatDate } from '@/utils/formatTime'
const props = defineProps<{ services: OpsService[]; compact?: boolean; fresh: boolean }>()
defineEmits<{ details: [] }>()
const filter = ref('')
const failOnly = ref(false)
const labels = { UP: '正常', DOWN: '不可用', UNKNOWN: '检查过期', NOT_CONFIGURED: '未接入' }
const reasons: Record<string, string> = {
  OK: '响应正常',
  TIMEOUT: '检查超时',
  INVALID_RESPONSE: '响应不符合预期',
  CONNECTION_FAILED: '连接失败',
  HTTP_ERROR: 'HTTP 异常',
  CHECK_FAILED: '检查失败'
}
const reason = (key: string) => reasons[key] ?? '未知原因'
const active = computed(() => props.services.filter((s) => s.status !== 'NOT_CONFIGURED'))
const pending = computed(() =>
  props.services.filter((s) => s.status === 'NOT_CONFIGURED').map((s) => s.name)
)
const lastError = (target: OpsService) => {
  const failure = target.checks.find((p) => p.status === 'DOWN')
  return failure && formatDate(failure.checkedAt) + ' · ' + reason(failure.reason)
}
const records = computed(() =>
  active.value
    .filter((s) => !filter.value || filter.value === s.key)
    .flatMap((s) =>
      s.checks
        .filter((c) => !failOnly.value || c.status === 'DOWN')
        .map((c) => ({ ...c, name: s.name }))
    )
    .sort((a, b) => b.checkedAt - a.checkedAt)
)
</script>

<style scoped lang="scss">
.services {
  font-size: 13px;
}
.service-line {
  margin: 18px 0;
}
.service-line .row {
  gap: 6px;
}
.service-line .row b,
.record-title h2 {
  margin-right: auto;
}
.UP {
  color: var(--el-color-success);
}
.DOWN {
  color: var(--el-color-danger);
}
.UNKNOWN {
  color: var(--el-color-warning);
}
.strip {
  display: grid;
  grid-template-columns: repeat(60, 1fr);
  gap: 2px;
  margin: 8px 0;
  min-height: 12px;
}
.strip i {
  background: currentColor;
  border-radius: 2px;
  opacity: 0.8;
}
.strip i.DOWN {
  border-radius: 0;
  opacity: 1;
  transform: scaleY(1.45);
}
.key {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
}
.record-title {
  margin: 26px 0 12px;
}
</style>
