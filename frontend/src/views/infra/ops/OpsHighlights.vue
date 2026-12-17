<template>
  <section class="highlights panel" aria-label="运维摘要">
    <div class="row quick">
      <div class="row">
        <button type="button" class="status" @click="emit('services')">
          <span class="dot" :class="{ ok: fresh && allUp }"></span>
          {{ fresh ? '服务正常' : '上次服务正常' }} <b>{{ up }} / {{ enabled.length }}</b>
        </button>
        <button v-if="canAlert" type="button" class="status" @click="emit('incident')">
          <span class="dot" :class="{ ok: alerts?.active === 0 && !alertFailure }"></span>
          未恢复告警 <b>{{ alertFailure ? '读取失败' : (alerts?.active ?? '—') }}</b>
        </button>
      </div>
      <div class="row">
        <el-button v-if="canReport" size="small" plain @click="emit('report')">
          <Icon icon="ep:document" class="mr-4px" />监控报告
        </el-button>
        <el-button v-if="canAgent" type="primary" size="small" @click="emit('agent')">
          <Icon icon="ep:chat-dot-round" class="mr-4px" />询问运维助手
        </el-button>
      </div>
    </div>
    <div v-if="canAlert || canPerformance" class="digest">
      <section v-if="canPerformance">
        <div class="row">
          <h3>慢接口排行 <small>近 15 分钟 · P95</small></h3>
          <button type="button" class="more" @click="emit('route')"
            >性能分析 <Icon icon="ep:arrow-right"
          /></button>
        </div>
        <p v-if="failed || !view || !view.ranking.length" class="muted">
          {{ failed ? '性能数据暂不可用' : view ? '暂无请求样本' : '正在读取接口统计…' }}
        </p>
        <template v-else>
          <div class="row trendline">
            <span class="muted"
              >{{ view.summary.requests }} 次请求 · {{ view.summary.slowRequests }} 次慢请求</span
            >
            <svg
              viewBox="0 0 140 24"
              preserveAspectRatio="none"
              role="img"
              aria-label="近 15 分钟接口 P95 趋势"
            >
              <rect
                v-for="(h, i) in heights"
                :key="i"
                :x="i * 9.4"
                :y="24 - h"
                width="6"
                :height="h"
                rx="2"
              />
            </svg>
          </div>
          <button
            v-for="r in view.ranking.slice(0, 3)"
            :key="r.method + r.route"
            type="button"
            class="entry"
            @click="emit('route', { method: r.method, route: r.route })"
          >
            <span :title="r.method + ' ' + r.route">{{ r.method }} {{ r.route }}</span
            ><b>{{ r.stats.p95 }} ms</b>
          </button>
        </template>
      </section>
      <section v-if="canAlert">
        <div class="row">
          <h3
            >最新告警 <small v-if="alerts && !alertFailure">{{ alerts.critical }} 条严重</small></h3
          >
          <button type="button" class="more" @click="emit('incident')"
            >告警中心 <Icon icon="ep:arrow-right"
          /></button>
        </div>
        <p v-if="alertFailure || !alerts || !alerts.items.length" class="muted">
          {{ alertFailure ? '告警读取失败' : alerts ? '暂无未恢复告警' : '正在读取告警…' }}
        </p>
        <button
          v-for="a in alertFailure ? [] : alerts?.items.slice(0, 3)"
          :key="a.id"
          type="button"
          class="entry incident-summary"
          @click="emit('incident', a.id)"
        >
          <span
            ><strong>#{{ a.id }}</strong> {{ a.evidence.name }} ·
            {{ subjects[a.evidence.subject] || a.evidence.subject }}</span
          >
          <span>{{ states[a.state] }} · {{ formatDate(a.startedAt, 'MM-DD HH:mm') }}</span>
        </button>
      </section>
    </div>
  </section>
</template>

<script setup lang="ts">
import {
  getPerformance,
  type ApiRoute,
  type OpsOverview,
  type PerformanceView
} from '@/api/infra/ops'
import type { AlertPage } from '@/api/infra/ops/alerts'
import { formatDate } from '@/utils/formatTime'
import { states, subjects } from './alertFormat'
const props = defineProps<{
  overview: OpsOverview
  fresh: boolean
  alerts?: AlertPage
  alertFailure: boolean
  canAlert: boolean
  canPerformance: boolean
  canAgent: boolean
  canReport: boolean
}>()
const emit = defineEmits<{
  services: []
  incident: [id?: number]
  route: [route?: ApiRoute]
  agent: []
  report: []
}>()
const enabled = computed(() => props.overview.services.filter((s) => s.status !== 'NOT_CONFIGURED'))
const up = computed(() => enabled.value.filter((s) => s.status === 'UP').length)
const allUp = computed(() => up.value > 0 && up.value === enabled.value.length)
const view = shallowRef<PerformanceView>()
const failed = ref(false)
const heights = computed(() => {
  const series = view.value?.trend.map((t) => t.stats?.p95) || []
  const max = Math.max(1, ...series.map((n) => n ?? 0))
  return series.map((n) => (n == null ? 0 : Math.max(2, Math.round((24 * n) / max))))
})
let busy = false
async function refresh(force = false) {
  if (
    !props.canPerformance ||
    busy ||
    (!force && view.value && props.overview.now - view.value.to < 30000)
  )
    return
  busy = true
  try {
    view.value = await getPerformance('15m')
    failed.value = false
  } catch {
    failed.value = true
  } finally {
    busy = false
  }
}
watch(
  () => props.overview.now,
  () => refresh(),
  { immediate: true }
)
defineExpose({ refresh })
</script>
<style scoped lang="scss">
.highlights {
  margin-bottom: 16px;
  font-size: 13px;
  font-variant-numeric: tabular-nums;
  button:not(.el-button) {
    display: flex;
    min-width: 0;
    gap: 8px;
    align-items: center;
    color: inherit;
    background: none;
    border: none;
    padding: 0;
    font: inherit;
    text-align: left;
    cursor: pointer;
    &:hover,
    &:focus-visible {
      color: var(--fm-blue-ink);
    }
  }
  .row {
    gap: 8px 16px;
  }
  .dot {
    width: 8px;
    height: 8px;
    border-radius: 50%;
    background: var(--el-color-warning);
  }
  .dot.ok {
    background: var(--el-color-success);
  }
  .status b {
    font-size: 16px;
  }
  .el-button + .el-button {
    margin-left: 0;
  }
  .digest {
    border-top: 1px solid var(--fm-line);
    padding-top: 12px;
    margin-top: 12px;
    display: grid;
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 14px 32px;
    section:only-child {
      grid-column: 1/-1;
    }
    small {
      font-size: 12px;
      margin-left: 6px;
      font-weight: 400;
      color: var(--el-text-color-regular);
    }
    .more {
      font-size: 12px;
      gap: 3px;
      color: var(--fm-blue-ink);
    }
    .entry {
      justify-content: space-between;
      width: 100%;
      margin-top: 7px;
      line-height: 1.4;
      span:first-child {
        overflow: hidden;
        white-space: nowrap;
        text-overflow: ellipsis;
      }
      :last-child {
        flex: none;
      }
      strong {
        color: var(--el-color-warning);
      }
    }
  }
  .trendline {
    margin-top: 7px;
  }
  svg {
    width: 105px;
    height: 20px;
    fill: var(--el-color-primary);
  }
}
@media (max-width: 950px) {
  .highlights .digest {
    grid-template-columns: minmax(0, 1fr);
  }
}
@media (max-width: 600px) {
  .highlights .digest .incident-summary {
    align-items: flex-start;
    flex-direction: column;
    gap: 2px;
  }
  .highlights .entry span:first-child {
    max-width: 100%;
  }
}
</style>
