<template>
  <div class="ops-home" :aria-busy="loading">
    <header class="ops-header">
      <div>
        <h1>智能运维中心</h1>
        <p v-if="status">{{ status.instanceId }} · 上次检查 {{ formatDate(status.checkedAt) }}</p>
        <p v-else>{{ loading ? '正在读取当前实例的配置' : '当前实例暂无检查结果' }}</p>
      </div>
      <el-button type="primary" :loading="loading" @click="refresh">
        <Icon v-if="!loading" icon="ep:refresh" class="mr-6px" />重新检查
      </el-button>
    </header>
    <el-alert
      v-if="failed"
      type="error"
      show-icon
      :closable="false"
      title="检查失败，请核对登录状态和服务连接后重试。"
    />
    <el-skeleton v-else-if="!status" :rows="6" animated />
    <div v-else class="ops-columns">
      <section class="panel" aria-labelledby="dependencies">
        <div class="panel-heading">
          <h2 id="dependencies">基础环境</h2>
          <span class="summary" role="status">{{ passed }} / {{ checks.length }} 项通过</span>
        </div>
        <ul>
          <li v-for="item in checks" :key="item.title" class="check">
            <span class="symbol"><Icon :icon="item.icon" :size="21" /></span>
            <div class="detail">
              <strong>{{ item.title }}</strong>
              <p>{{ item.description }}</p>
            </div>
            <el-tag :type="item.ok ? 'success' : 'warning'" effect="light" round>
              {{ item.ok ? '通过' : '待检查' }}
            </el-tag>
          </li>
        </ul>
      </section>
      <section class="panel" aria-labelledby="permissions">
        <div class="panel-heading">
          <h2 id="permissions">当前账号权限</h2>
          <span class="summary">已授权 {{ permissions.length }} 项</span>
        </div>
        <ul>
          <li v-for="entry in permissions" :key="entry.key" class="permission">
            <Icon icon="ep:circle-check" :size="18" />
            <span>{{ entry.label }}</span>
            <code>{{ entry.key }}</code>
          </li>
        </ul>
        <p class="note">仅列出当前账号持有的权限。实际可用功能以已上线的页面为准。</p>
      </section>
    </div>
  </div>
</template>

<script setup lang="ts">
import { getOpsBootstrap, type OpsBootstrap } from '@/api/infra/ops'
import { formatDate } from '@/utils/formatTime'

defineOptions({ name: 'InfraOps' })
const status = ref<OpsBootstrap>()
const loading = ref(false)
const failed = ref(false)
const labels: Record<string, string> = {
  'infra:ops:monitor': '查看监控',
  'infra:ops:log': '查看日志',
  'infra:ops:performance': '性能分析',
  'infra:ops:alert': '查看与确认告警',
  'infra:ops:rule': '配置告警规则',
  'infra:ops:agent': '使用运维助手',
  'infra:ops:report': '查看与导出报告'
}
const permissions = computed(() =>
  (status.value?.permissions || []).map((key) => ({ key, label: labels[key] || key }))
)
const checks = computed(() => {
  const s = status.value
  if (!s) return []
  return [
    { title: '运维接口', icon: 'ep:connection', ok: true, description: '当前实例已响应授权请求' },
    {
      title: 'MySQL',
      icon: 'ep:coin',
      ok: s.databaseAvailable,
      description: s.databaseAvailable ? '可读取当前数据库的表结构' : '无法读取数据库结构'
    },
    {
      title: 'Redis',
      icon: 'ep:box',
      ok: s.redisAvailable,
      description: s.redisAvailable ? '已收到 PONG 响应' : '未收到有效响应'
    },
    {
      title: '运维数据表',
      icon: 'ep:grid',
      ok: s.databaseAvailable && s.readyTables === s.expectedTables,
      description: s.databaseAvailable
        ? `已识别 ${s.readyTables} / ${s.expectedTables} 张表`
        : '数据库不可用，暂时无法检查'
    }
  ]
})
const passed = computed(() => checks.value.filter((row) => row.ok).length)
const refresh = async () => {
  if (loading.value) return
  loading.value = true
  failed.value = false
  try {
    status.value = await getOpsBootstrap()
  } catch {
    status.value = undefined
    failed.value = true
  } finally {
    loading.value = false
  }
}
onMounted(refresh)
</script>

<style scoped lang="scss">
.ops-home {
  max-width: 1340px;
  margin: 0 auto;
  padding: clamp(4px, 1.8vw, 24px);
  color: var(--el-text-color-primary);
  h1,
  h2,
  p,
  ul {
    margin: 0;
  }
  h1 {
    font-size: 24px;
    font-weight: 650;
  }
  h2 {
    font-size: 17px;
    font-weight: 600;
  }
  p {
    color: var(--el-text-color-regular);
    font-size: 13px;
    line-height: 1.6;
  }
  ul {
    padding: 0;
    list-style: none;
  }
  li {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  li + li {
    border-top: 1px solid var(--el-border-color-lighter);
  }
}
.ops-header,
.panel-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.ops-header {
  margin-bottom: 22px;
  p {
    margin-top: 6px;
  }
}
.ops-columns {
  display: grid;
  gap: 20px;
  grid-template-columns: 1.15fr 1fr;
}
.panel {
  min-width: 0;
  border: 1px solid var(--fm-line);
  border-radius: var(--fm-panel-radius);
  padding: 20px 24px;
  background: var(--fm-card-glass), var(--fm-card);
  backdrop-filter: var(--fm-card-filter);
}
.panel-heading {
  margin-bottom: 14px;
}
.summary {
  font-size: 13px;
  color: var(--el-text-color-regular);
}
.check {
  padding: 22px 0;
}
.detail {
  flex: 1;
  strong {
    font-size: 15px;
    font-weight: 600;
  }
  p {
    margin-top: 4px;
  }
}
.symbol {
  width: 42px;
  height: 42px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  background: var(--fm-card);
  color: var(--fm-blue-ink);
}
.permission {
  min-height: 42px;
  padding: 6px 0;
  font-size: 14px;
  flex-wrap: wrap;
  :deep(.iconify) {
    color: var(--el-color-success);
  }
  code {
    margin-left: auto;
    font:
      13px/1.5 Consolas,
      ui-monospace,
      monospace;
    color: var(--fm-text);
  }
}
.panel .note {
  margin-top: 14px;
}
@media (max-width: 980px) {
  .ops-columns {
    grid-template-columns: 1fr;
  }
  .panel {
    padding: 18px 16px;
  }
}
@media (max-width: 520px) {
  .ops-home li {
    gap: 8px;
  }
  .permission code {
    width: 100%;
    padding-left: 26px;
  }
  .symbol {
    display: none;
  }
}
</style>
