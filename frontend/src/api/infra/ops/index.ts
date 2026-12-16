import request from '@/config/axios'
import type { ServerSnapshot, SqlSummary } from '@/api/infra/monitor'

export interface OpsBootstrap {
  instanceId: string
  checkedAt: number
  databaseAvailable: boolean
  redisAvailable: boolean
  readyTables: number
  expectedTables: number
  permissions: string[]
}

export const getOpsBootstrap = (): Promise<OpsBootstrap> =>
  request.get({ url: '/infra/ops/bootstrap' })

export interface OpsService {
  key: string
  name: string
  type: string
  status: 'UP' | 'DOWN' | 'UNKNOWN' | 'NOT_CONFIGURED'
  checks: { checkedAt: number; status: string; latencyMs?: number; reason: string }[]
}

export interface OpsSnapshot {
  sampledAt: number
  diskAt: number
  databaseAt: number
  server: ServerSnapshot
  metrics: Record<string, number | undefined>
  pools: {
    id: number
    type: string
    enabled: boolean
    sqlEnabled: boolean
    values: Record<string, number | undefined>
    sql: SqlSummary[]
  }[]
  unavailable: string[]
}

export interface OpsOverview {
  instanceId: string
  now: number
  sample?: OpsSnapshot
  services: OpsService[]
}

export interface OpsSeries {
  range: string
  metric: string
  stepSeconds: number
  from: number
  to: number
  points: { at: number; value?: number }[]
}

export const getOpsOverview = (): Promise<OpsOverview> => request.get({ url: '/infra/ops/monitor' })

export const getOpsHistory = (metric: string, range: string): Promise<OpsSeries> =>
  request.get({ url: '/infra/ops/history', params: { metric, range } })

export interface LogQuery {
  category?: string
  level?: string
  instance?: string
  keyword?: string
  route?: string
  traceId?: string
  source?: string
  archive?: string
  from?: number
  to?: number
  pageNo?: number
  pageSize?: number
}

export interface LogEntry {
  time: number
  category: string
  level: string
  logger?: string
  instance: string
  message: string
  traceId?: string
  method?: string
  route?: string
  handler?: string
  durationMs?: number
  httpStatus?: number
  code?: number
  exception?: string
  rootCause?: string
  stack?: string[]
}

export interface LogHit {
  file: string
  entry: LogEntry
}

export interface LogPage {
  rows: LogHit[]
  total: number
  partial: boolean
  skipped: number
  archives: string[]
  instance: string
  until: number
  limit: number
}

export const searchOpsLogs = (data: LogQuery): Promise<LogPage> =>
  request.post({ url: '/infra/ops/logs/search', data })
export const exportOpsLogs = (data: LogQuery): Promise<LogPage> =>
  request.post({ url: '/infra/ops/logs/export', data })
