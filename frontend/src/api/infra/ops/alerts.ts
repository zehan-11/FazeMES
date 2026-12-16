import request from '@/config/axios'

export interface Policy {
  threshold: number
  seconds: number
  failures: number
  recoveries: number
  minimum: number
}

export interface AlertRule {
  id: number
  metric: string
  name: string
  severity: 'WARN' | 'CRITICAL'
  policy: Policy
  changedAt: number
}

export interface Reading {
  at: number
  value: number
  reason?: string
  requests: number
  errors: number
  requestTrace?: string
}

export interface AlertEvent {
  id: number
  ruleId: number
  state: 'OPEN' | 'ACKNOWLEDGED' | 'RECOVERING' | 'RECOVERED'
  severity: AlertRule['severity']
  startedAt: number
  lastSeenAt: number
  occurrences: number
  acknowledgedBy?: number
  acknowledgedAt?: number
  recoveredAt?: number
  evidence: {
    name: string
    metric: string
    subject: string
    traceId: string
    policy: Policy
    first: Reading
    trigger: Reading
    latest: Reading
    healthy: number
    steps: { action: string; at: number; value: number }[]
  }
}

export interface AlertPage {
  instance: string
  now: number
  evaluatedAt?: number
  active: number
  critical: number
  recovered: number
  items: AlertEvent[]
}

export interface AlertDetail {
  instance: string
  now: number
  event: AlertEvent
  diagnoses: { id: number; status: string; at: number }[]
}

const url = '/infra/ops/alerts'
export const getAlerts = (history = false, page = 1): Promise<AlertPage> =>
  request.get({ url, params: { history, page } })
export const getAlertDetail = (id: number): Promise<AlertDetail> =>
  request.get({ url: url + '/detail', params: { id } })
export const acknowledge = (id: number): Promise<AlertEvent> =>
  request.post({ url: url + '/acknowledge', params: { id } })
export const getRules = (): Promise<AlertRule[]> => request.get({ url: url + '/rules' })
export const setRule = (id: number, data: Policy): Promise<boolean> =>
  request.post({ url: url + '/rules', params: { id }, data })
