<template>
  <div class="activity">
    <header>
      <el-tag :type="source === 'rmi' ? 'success' : 'warning'">
        {{
          source === 'rmi'
            ? 'RMI 远程统计'
            : source === 'fallback'
              ? '远程不可用 · 本地统计'
              : '本地统计'
        }}
      </el-tag>
      <el-button :loading="busy" @click="load">刷新记录</el-button>
    </header>
    <h3>ERP 工单查询</h3>
    <form @submit.prevent="query">
      <el-input
        v-model.trim="order"
        :disabled="querying"
        aria-label="工单ID"
        placeholder="输入工单ID或选择下方记录"
      />
      <el-button native-type="submit" type="primary" :loading="querying">查询进度</el-button>
    </form>
    <small>通过 SOAP 查询当前工单。进度按已产量与计划量计算。</small>
    <p v-if="error" role="alert">{{ error }}</p>
    <section v-else-if="result" class="summary">
      <strong>{{ result.code }}</strong>
      <div>{{ result.done }} / {{ result.plan }} {{ result.unit }}</div>
      <el-progress
        v-if="result.percent"
        :percentage="Math.min(100, Number(result.percent))"
        :format="() => result?.percent + '%'"
      />
      <div v-else>暂无有效计划量</div>
    </section>
    <h3>全厂生产动态</h3>
    <small>最近30个事件 · 点击工单ID查询进度</small>
    <p v-if="listError" role="alert">记录暂时无法加载，请稍后刷新。</p>
    <el-empty v-else-if="!items.length && !busy" description="暂无生产动态" />
    <article
      v-for="item in items"
      :key="item.eventId + item.kind"
      :class="{ warning: item.kind === 'mes.quality.warning' }"
    >
      <header>
        <el-button link type="primary" :disabled="querying" @click="select(item.workOrderId)"
          >工单ID {{ item.workOrderId }}</el-button
        >
        <small>{{ item.eventTime }}</small>
      </header>
      <div>{{
        item.message || item.sourceCode + (item.sent ? ' · 已投递，等待处理' : ' · 等待投递')
      }}</div>
      <small>{{ item.eventId }} · 投递尝试 {{ item.attempts }} 次</small>
    </article>
  </div>
</template>

<script setup lang="ts">
import { DashboardApi, type ProductionDashboard, type ProductionEvent } from '@/api/mes/dashboard'
import { formatToken, getAccessToken, getTenantId } from '@/utils/auth'

defineProps<{ source?: ProductionDashboard['statisticsSource'] }>()
const items = ref<ProductionEvent[]>([])
const busy = ref(false)
const listError = ref(false)
const querying = ref(false)
const order = ref('')
const error = ref('')
const result = ref<{ code: string; plan: string; done: string; unit: string; percent: string }>()

async function load() {
  busy.value = true
  listError.value = false
  try {
    items.value = await DashboardApi.activity()
  } catch {
    items.value = []
    listError.value = true
  } finally {
    busy.value = false
  }
}
onMounted(load)

function select(id: number) {
  order.value = String(id)
  query()
}

async function query() {
  if (querying.value) return
  result.value = undefined
  error.value = ''
  if (!/^[1-9]\d{0,18}$/.test(order.value)) {
    error.value = '请输入有效的工单ID'
    return
  }
  querying.value = true
  try {
    const response = await fetch('/ws', {
      method: 'POST',
      redirect: 'error',
      headers: {
        'Content-Type': 'text/xml;charset=UTF-8',
        Authorization: formatToken(getAccessToken()),
        'tenant-id': String(getTenantId())
      },
      body: `<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
        <GetWorkOrderProgressRequest xmlns="urn:fazemes:production:v1"><id>${order.value}</id></GetWorkOrderProgressRequest>
      </s:Body></s:Envelope>`,
      signal: AbortSignal.timeout(6000)
    })
    const doc = new DOMParser().parseFromString(await response.text(), 'application/xml')
    const text = (name: string) => doc.getElementsByTagNameNS('*', name)[0]?.textContent || ''
    if (!response.ok || !text('code') || doc.querySelector('parsererror')) {
      const fault = text('faultstring')
      error.value =
        fault === 'Order not found'
          ? '工单不存在'
          : fault === 'Permission denied'
            ? '登录已失效或无权查看该工单'
            : '工单查询服务暂不可用'
      return
    }
    result.value = {
      code: text('code'),
      plan: text('quantity'),
      done: text('quantityProduced'),
      unit: text('unitMeasureName'),
      percent: text('percent')
    }
  } catch {
    error.value = '无法连接工单查询服务，请稍后重试'
  } finally {
    querying.value = false
  }
}
</script>

<style scoped>
.activity {
  color: var(--el-text-color-primary);
  line-height: 1.65;
}
header,
form {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
h3 {
  margin: 22px 0 8px;
  font-size: 16px;
}
small {
  color: var(--el-text-color-secondary);
}
article,
.summary {
  margin-top: 12px;
  padding: 14px;
  border: 1px solid var(--el-border-color-light);
  border-radius: 8px;
}
.summary {
  background: var(--el-fill-color-light);
  font-variant-numeric: tabular-nums;
}
.warning {
  border-left: 4px solid var(--el-color-warning);
}
[role='alert'] {
  color: var(--el-color-danger);
}
</style>
