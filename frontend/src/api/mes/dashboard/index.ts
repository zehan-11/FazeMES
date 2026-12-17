import request from '@/config/axios'
export interface Machine {
  id: number
  name: string
  code: string
  status: number
  workshopId: number
  stationId?: number | null
}
export interface ProductionDashboard {
  warehouses?: {
    id: number
    name: string
    code: string
    stockLines: number
    held: number
    inbound: number
    outbound: number
  }[]
  machines: Machine[]
  alerts: { id: number; stationId: number; reason: string; raisedAt: string }[]
  recent: {
    id: number
    stationId: number
    produced: string | number
    rejected: string | number
    reportedAt: string
  }[]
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
  hourly?: { hourOfDay: number; produced: number | string; qualified: number | string }[]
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
  production: (params: { workshopId?: number; workstationId?: number; date: string }) =>
    request.get<ProductionDashboard>({ url: '/mes/dashboard/production', params })
}
