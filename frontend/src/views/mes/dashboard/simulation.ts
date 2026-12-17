import dayjs from 'dayjs'
import type { ProductionDashboard } from '@/api/mes/dashboard'

export interface SimulationEvent {
  run: number
  tick: number
  line: number
  output: number
  rejects: number
  alarm: string
}

export const cycleLength = 160

export function newShift(): ProductionDashboard {
  const now = dayjs()
  const date = now.format('YYYY-MM-DD')
  const workstations = Array.from({ length: 8 }, (_, i) => ({
    id: i + 1,
    name: '精加工 ' + String(i + 1).padStart(2, '0') + ' 线',
    workshopId: 1
  }))
  const tasks = workstations.map(({ id, name }) => ({
    id,
    name,
    code: 'SIM-T0' + id,
    workstationId: id,
    workOrderId: id,
    quantity: 300,
    producedQuantity: 48 + id * 5,
    status: 1,
    startTime: date + ' 00:00:00',
    endTime: date + ' 23:59:59'
  }))
  const produced = tasks.reduce((sum, t) => sum + t.producedQuantity, 0)
  const cities: ProductionDashboard['regionalDistribution']['cities'] = [
    { name: '上海市', value: 3, coordinate: [121.47, 31.23] },
    { name: '成都市', value: 2, coordinate: [104.07, 30.57] },
    { name: '深圳市', value: 2, coordinate: [114.06, 22.54] },
    { name: '北京市', value: 1, coordinate: [116.41, 39.9] }
  ]
  const trend = [1710, 1950, 1820, 2020, 1980, 2160, produced].map((n, i) => ({
    day: now.subtract(6 - i, 'day').format('YYYY-MM-DD'),
    produced: n,
    qualified: n - (i === 6 ? 8 : 32 + i)
  }))
  return {
    produced,
    qualified: produced - 8,
    rejected: 8,
    target: 2400,
    taskCount: 8,
    feedbackCount: 8,
    pendingInspection: 0,
    activeAndon: 0,
    shortageAvailable: true,
    shortageWorkOrderCount: 0,
    updatedAt: now.toISOString(),
    date,
    basis: '独立模拟数据，不写入生产系统',
    regionalDistribution: {
      cities,
      totalOrderCount: 8,
      locatedOrderCount: 8,
      unlocatedOrderCount: 0,
      basis: '虚拟订单分布'
    },
    workshops: [{ id: 1, name: '模拟车间' }],
    workstations,
    tasks,
    workOrders: tasks.map((t) => ({
      ...t,
      code: 'SIM-0' + t.id,
      name: '精密衬套 ' + t.id + ' 批'
    })),
    trend,
    hourly: [{ hourOfDay: now.hour(), produced, qualified: produced - 8 }],
    machines: workstations.map((s) => ({ ...s, stationId: s.id, code: 'CNC-0' + s.id, status: 2 })),
    warehouses: [
      { id: 1, code: 'R1', name: '模拟原料仓', stockLines: 48, held: 0, inbound: 12, outbound: 8 },
      { id: 2, code: 'L1', name: '模拟线边仓', stockLines: 16, held: 0, inbound: 8, outbound: 8 },
      { id: 3, code: 'F1', name: '模拟成品仓', stockLines: 24, held: 0, inbound: 8, outbound: 3 }
    ],
    devices: [{ status: 2, count: 8 }],
    alerts: [],
    recent: []
  }
}

// A fault holds its machine until the next visit to this line, eight steps later.
export function advance(d: ProductionDashboard, e: SimulationEvent) {
  const now = dayjs()
  const machine = d.machines[e.line]
  const id = machine.id
  if (d.alerts.some((a) => a.stationId === id && a.id < 0)) return
  d.alerts = d.alerts.filter((a) => a.stationId !== id)
  machine.status = 2
  if (e.alarm) {
    d.alerts.unshift({ id: e.tick, stationId: id, reason: e.alarm, raisedAt: now.toISOString() })
    machine.status = e.alarm.includes('检修') ? 3 : 1
  }
  syncStatus(d)
  if (d.warehouses) {
    d.warehouses[1].outbound++
    d.warehouses[2].inbound++
  }
  d.produced = Number(d.produced) + e.output
  d.qualified = Number(d.qualified) + e.output - e.rejects
  d.rejected = Number(d.rejected) + e.rejects
  d.feedbackCount++
  d.updatedAt = now.toISOString()
  for (const row of [d.tasks[e.line], d.workOrders[e.line]])
    row.producedQuantity = Number(row.producedQuantity) + e.output
  Object.assign(d.trend[6], { produced: d.produced, qualified: d.qualified })
  const hours = d.hourly!
  let hour = hours.find((h) => h.hourOfDay === now.hour())
  if (!hour) {
    hour = { hourOfDay: now.hour(), produced: 0, qualified: 0 }
    hours.push(hour)
  }
  hour.produced = Number(hour.produced) + e.output
  hour.qualified = Number(hour.qualified) + e.output - e.rejects
  d.recent.unshift({
    id: e.tick,
    stationId: id,
    produced: e.output,
    rejected: e.rejects,
    reportedAt: d.updatedAt
  })
  d.recent.length = Math.min(12, d.recent.length)
}
function syncStatus(d: ProductionDashboard) {
  d.activeAndon = d.alerts.length
  d.pendingInspection = d.alerts.filter((a) => a.reason.includes('复检')).length
  d.shortageWorkOrderCount = d.alerts.filter((a) => a.reason.includes('缺料')).length
  d.devices = [2, 1, 3].map((status) => ({
    status,
    count: d.machines.filter((m) => m.status === status).length
  }))

  if (d.warehouses) d.warehouses[1].held = d.pendingInspection
}

export const incidents = [
  '设备故障 · 停机检修',
  '物料短缺 · 缺料待补',
  '质量异常 · 隔离复检'
] as const
export function intervene(d: ProductionDashboard, line: number, reason: string) {
  const machine = d.machines[line]
  if (!machine) return
  const id = machine.id
  d.alerts = d.alerts.filter((a) => a.stationId !== id)
  machine.status = reason === incidents[0] ? 3 : reason ? 1 : 2
  if (reason) d.alerts.unshift({ id: -id, stationId: id, reason, raisedAt: dayjs().toISOString() })
  syncStatus(d)
}

export function rushOrder(d: ProductionDashboard, line: number) {
  const task = d.tasks[line]
  const order = d.workOrders[line]
  if (!task || order.name.startsWith('加急')) return
  order.name = '加急 · ' + order.name
  task.name = '加急 · ' + task.name
  task.quantity = order.quantity = Number(order.quantity) + 60
  d.target = Number(d.target) + 60
}
