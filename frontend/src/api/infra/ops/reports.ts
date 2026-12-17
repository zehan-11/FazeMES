import request from '@/config/axios'
import type { ApiResource, ApiSummary, OpsService } from './index'
import type { AgentAnswer } from './agent'
import type { AlertEvent } from './alerts'

export type ReportKind = 'MONITOR' | 'PERFORMANCE' | 'DIAGNOSIS'
export interface ReportInput {
  type: ReportKind
  range?: string
  diagnosisId?: number
}
export interface ReportEntry {
  id: number
  at: number
  sha256: string
  range?: string
  alertId?: number
  diagnosisId?: number
}
export interface DiagnosisSource {
  id: number
  at: number
  alertId: number
  title: string
  status: string
}
interface Monitor {
  sampledAt: number
  diskAt: number
  databaseAt: number
  osName: string
  processors: number
  javaVersion: string
  uptimeMillis: number
  heapMax: number
  gcCount: number
  gcMillis: number
  metrics: Record<string, number | undefined>
  unavailable: string[]
  disks: { volume: string; total: number; usable: number }[]
  pools: {
    type: string
    enabled: boolean
    active: number
    idle: number
    maxActive: number
    waiting: number
    errors: number
  }[]
  services: (Omit<OpsService, 'type' | 'checks'> & {
    checkedAt?: number
    latencyMs?: number
    reason?: string
  })[]
}
interface Measurement {
  avg: number
  p95: number
  p99: number
  sql: number
  throughput: number
  cpu: number
  n: number
}
interface Performance {
  range: string
  from: number
  to: number
  slowMs: number
  delayed: boolean
  dropped: number
  legacyDashboard: boolean
  summary: ApiSummary
  ranking: { method: string; route: string; stats: ApiSummary }[]
  minutes: { at: number; requests: number; slowRequests: number; errors: number; p95: number }[]
  resources: ApiResource[]
  benchmark: {
    users: number
    date: string
    warmup: number
    seconds: number
    rounds: number
    before: Measurement
    after: Measurement
  }[]
}
interface Diagnosis {
  diagnosisId: number
  diagnosedAt: number
  summary: string
  verification: string
  facts: AgentAnswer['evidence']['facts']
  analysis: AgentAnswer['result']
  alert: Pick<
    AlertEvent,
    'id' | 'state' | 'severity' | 'startedAt' | 'lastSeenAt' | 'occurrences' | 'recoveredAt'
  > & {
    name: string
    subject: string
    metric: string
    traceId: string
    healthy: number
    required: number
    steps: AlertEvent['evidence']['steps']
  }
  logs: { at: number; level: string; message: string }[]
  partialLogs: boolean
}
export interface ReportDocument {
  report: {
    schemaVersion: number
    type: ReportKind
    instance: string
    generatedAt: number
    title: string
    monitor?: Monitor
    performance?: Performance
    diagnosis?: Diagnosis
  }
  sha256: string
}
export interface ReportDetail {
  id: number
  document: ReportDocument
}

const api = '/infra/ops/reports'
export const listReports = (
  type: ReportKind,
  page: number
): Promise<{ total: number; items: ReportEntry[] }> =>
  request.get({ url: api, params: { type, page } })
export const getReport = (id: number): Promise<ReportDetail> =>
  request.get({ url: api + '/detail', params: { id } })
export const getReportSources = (): Promise<DiagnosisSource[]> =>
  request.get({ url: api + '/sources' })
export const createReport = (data: ReportInput): Promise<ReportDetail> =>
  request.post({ url: api, data })
export const downloadReport = (id: number): Promise<Blob> =>
  request.download({ url: api + '/file', params: { id } })
export const inspectReport = (
  file: File
): Promise<{ valid: boolean; message: string; document?: ReportDocument }> =>
  request.post({ url: api + '/verify', data: file, headersType: 'application/octet-stream' })
