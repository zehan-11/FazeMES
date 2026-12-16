import request from '@/config/axios'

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
