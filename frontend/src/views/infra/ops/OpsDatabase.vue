<template>
  <section class="panel">
    <div class="row"><h2>Redis</h2><span class="muted">INFO · 当前实例累计命中率</span></div>
    <dl>
      <div
        ><dt>内存占用</dt><dd>{{ bytes(sample.metrics.redisMemory) }}</dd></div
      >
      <div
        ><dt>客户端连接</dt><dd>{{ sample.metrics.redisClients ?? '—' }}</dd></div
      >
      <div
        ><dt>键命中率</dt><dd>{{ percent(sample.metrics.redisHitRate) }}</dd></div
      >
    </dl>
  </section>
  <p v-if="!sample.pools.length">本次采样未取得连接池数据</p>
  <section v-for="pool in sample.pools" :key="pool.id" class="panel">
    <div class="row">
      <h2>Druid 连接池 #{{ pool.id }} · {{ pool.type }}</h2>
      <span class="muted"
        >{{ pool.enabled ? '已启用' : '未启用' }} · {{ formatDate(sample.databaseAt) }} 采集</span
      >
    </div>
    <dl>
      <div v-for="(label, key) in fields" :key="key"
        ><dt>{{ label }}</dt
        ><dd>{{ pool.values[key] ?? '—' }}</dd></div
      >
    </dl>
    <h3>SQL 执行统计</h3>
    <p v-if="!pool.sqlEnabled">该连接池尚未启用 SQL 统计</p>
    <template v-else>
      <p class="muted">仅显示指纹和统计值。最多展示 50 条记录，点击列名排序。</p>
      <el-table
        :data="pool.sql"
        :default-sort="{ prop: 'maxMillis', order: 'descending' }"
        max-height="440"
        empty-text="暂无执行记录"
      >
        <el-table-column prop="digest" label="SQL 指纹" min-width="168" />
        <el-table-column prop="operation" label="操作" min-width="100" />
        <el-table-column prop="executeCount" label="执行次数" min-width="110" sortable />
        <el-table-column prop="errorCount" label="错误" min-width="88" sortable />
        <el-table-column label="平均 (ms)" min-width="120" sortable :sort-method="compareAverage">
          <template #default="{ row }">{{
            row.executeCount ? average(row).toFixed(2) : '—'
          }}</template>
        </el-table-column>
        <el-table-column prop="maxMillis" label="最长 (ms)" min-width="120" sortable />
        <el-table-column prop="totalMillis" label="累计 (ms)" min-width="120" sortable />
      </el-table>
    </template>
  </section>
</template>

<script setup lang="ts">
import type { OpsSnapshot } from '@/api/infra/ops'
import type { SqlSummary } from '@/api/infra/monitor'
import { formatDate } from '@/utils/formatTime'
import { bytes, percent } from './format'
defineProps<{ sample: OpsSnapshot }>()
const fields = {
  active: '活跃连接',
  idle: '空闲连接',
  maxActive: '连接上限',
  peakActive: '活跃峰值',
  waiting: '等待线程',
  waitCount: '累计等待',
  errors: '累计错误',
  sqlCount: 'SQL 执行',
  sqlErrors: 'SQL 错误'
}
const average = (row: SqlSummary) => (row.executeCount ? row.totalMillis / row.executeCount : -1)
const compareAverage = (a: SqlSummary, b: SqlSummary) => average(a) - average(b)
</script>
