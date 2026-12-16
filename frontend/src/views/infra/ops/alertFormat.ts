import type { Policy } from '@/api/infra/ops/alerts'

export const states = {
  OPEN: '告警中',
  ACKNOWLEDGED: '已确认',
  RECOVERING: '恢复观察',
  RECOVERED: '已恢复'
}
export const subjects: Record<string, string> = {
  demoRedis: 'Redis 演练实例',
  backend: 'MES 后端',
  frontend: 'Web 前端',
  redis: 'Redis',
  mysql: 'MySQL'
}
export const reasons: Record<string, string> = {
  CONNECTION_FAILED: '连接失败',
  TIMEOUT: '检查超时',
  INVALID_RESPONSE: '响应不符',
  HTTP_ERROR: 'HTTP 异常',
  CHECK_FAILED: '检查失败',
  OK: '检查通过'
}
export const showValue = (metric: string, value: number) => {
  if (metric === 'service') return value ? '不可用' : '正常'
  if (metric === 'deadlocked') return value + ' 个'
  if (metric === 'p95') return value + ' ms'
  return Number(value.toFixed(2)) + '%'
}
export const condition = (metric: string, p: Policy) => {
  if (metric === 'service') return '连续 ' + p.failures + ' 次检查失败'
  const unit = p.minimum ? ' 分钟' : ' 次'
  const hold = p.seconds ? '持续 ' + p.seconds + ' 秒' : ''
  const count = p.failures > 1 || p.minimum ? '连续 ' + p.failures + unit : ''
  return [
    '> ' + showValue(metric, p.threshold),
    hold,
    count,
    p.minimum ? '每分钟 ≥ ' + p.minimum + ' 次请求' : ''
  ]
    .filter(Boolean)
    .join(' · ')
}
