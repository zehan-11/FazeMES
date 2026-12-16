import request from '@/config/axios'
export interface ProductionEvent {
  eventId: string
  sourceCode: string
  workOrderId: number
  attempts: number
  sent: boolean | number
  eventTime: string
  kind?: string
  message?: string
}

export interface ProductionDashboard {
  statisticsSource?: 'local' | 'fallback' | 'rmi'
  eventsEnabled?: boolean
  produced: number | string
  qualified: number | string
  rejected: number | string
  target: number | string
  taskCount: number
  feedbackCount: number
  pendingInspection: number
  activeAndon: number
  shortageAvailable: boolean
  shortageWorkOrderCount?: number
  updatedAt: string
  date: string
  basis: string
  availability?: { latestActivityDate: string | null }
  regionalDistribution: {
    cities: { name: string; value: number; coordinate: [number, number] }[]
    totalOrderCount: number
    locatedOrderCount: number
    unlocatedOrderCount: number
    basis: string
  }
  workshops: { id: number; name: string }[]
  workstations: { id: number; name: string; workshopId: number }[]
  trend: { day: string; produced: number | string; qualified: number | string }[]
  devices: { status: number; count: number }[]
  tasks: {
    id: number
    code: string
    name: string
    workstationId: number
    workOrderId: number
    quantity: number | string
    producedQuantity: number | string
    status: number
    startTime: string
    endTime: string
  }[]
  workOrders: {
    id: number
    code: string
    name: string
    quantity: number | string
    producedQuantity: number | string
    status: number
  }[]
}
export const DashboardApi = {
  activity: () => request.get<ProductionEvent[]>({ url: '/mes/dashboard/activity' }),
  production: (params: { workshopId?: number; workstationId?: number; date: string }) =>
    request.get<ProductionDashboard>({ url: '/mes/dashboard/production', params })
}
