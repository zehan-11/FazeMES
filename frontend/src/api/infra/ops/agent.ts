import request from '@/config/axios'

export type AssistantStatus = 'AI' | 'MODEL_UNAVAILABLE' | 'INVALID_OUTPUT' | 'NO_EVIDENCE'
export interface AgentEntry {
  id: number
  title: string
  status: AssistantStatus
  at: number
}

export interface EvidenceLink {
  ref: string
  tool: string
  label: string
  text: string
  at: number
  destination: 'alerts' | 'metric' | 'services' | 'database' | 'performance' | 'logs'
  key?: string
  range: string
}

export interface AgentAnswer {
  id: number
  evidence: {
    instance: string
    at: number
    title: string
    summary: string
    severity: string
    verification?: string
    plan: { intent: string; incident?: number }
    tools: string[]
    facts: EvidenceLink[]
  }
  result: {
    status: AssistantStatus
    model?: string
    inputTokens: number
    outputTokens: number
    question?: string
    checks: { ref: string; possibility: string; action: string }[]
  }
}

const api = '/infra/ops/agent'
export const askOps = (
  question: string,
  alertId?: number,
  followUpTo?: number
): Promise<AgentAnswer> =>
  request.post({ url: api + '/ask', data: { question, alertId, followUpTo }, timeout: 35000 })
export const recentOps = (): Promise<AgentEntry[]> => request.get({ url: api + '/recent' })
export const readDiagnosis = (id: number): Promise<AgentAnswer> =>
  request.get({ url: api + '/detail', params: { id } })
