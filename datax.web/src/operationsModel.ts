export interface Day {
  date: string
  total: number
  succeeded: number
  failed: number
  cancelled: number
  running: number
  averageSeconds: number
}

export interface InstanceRef {
  objectType: 'TASK' | 'WORKFLOW'
  objectId: number
  runId: number
  name: string
  message: string
}
export interface Problem extends InstanceRef {
  status: 'FAILED'
  startTime: string
}
export interface Alert extends InstanceRef {
  id: number
  projectId: number
  kind: 'FAILED' | 'TIMEOUT' | 'EMPTY' | 'QUALITY' | 'MISSED' | 'SCHEMA' | 'DEPENDENCY'
  missedFrom?: string
  missedTo?: string
  handled: boolean
  addedTime: string
  handledTime?: string
}
export interface OperationsData {
  days: Day[]
  exceptions: Problem[]
  alerts: Alert[]
  openCount: number
}
export const kinds = {
  FAILED: '运行失败', TIMEOUT: '运行超时', EMPTY: '空数据', QUALITY: '数据质量',
  MISSED: '调度漏跑', SCHEMA: '结构变更', DEPENDENCY: '外部上游未就绪',
}

// 以服务端 UTC+8 的自然日分组，日期运算与浏览器的夏令时无关。
export const shanghaiToday = (now = Date.now()) => new Date(now + 8 * 3600_000).toISOString().slice(0, 10)
function monthStart(month: string) {
  return new Date(month + '-01T00:00:00Z')
}
export function shiftMonth(month: string, by: number) {
  const date = monthStart(month)
  date.setUTCMonth(date.getUTCMonth() + by)
  return date.toISOString().slice(0, 7)
}
export const weekdayOffset = (month: string) => (monthStart(month).getUTCDay() + 6) % 7

export function aggregate(days: Day[]) {
  let total = 0
  let succeeded = 0
  let failed = 0
  let running = 0
  let cancelled = 0
  let seconds = 0
  for (const d of days) {
    total += d.total
    succeeded += d.succeeded
    failed += d.failed
    running += d.running
    cancelled += d.cancelled
    seconds += d.averageSeconds * (d.succeeded + d.failed)
  }
  const completed = succeeded + failed
  return {
    total, succeeded, failed, running, cancelled,
    successRate: completed ? 100 * succeeded / completed : null,
    averageSeconds: completed ? seconds / completed : null,
  }
}

export function duration(value: number | null) {
  if (value == null) return '—'
  if (value > 0 && value < .1) return '<0.1 秒'
  const seconds = Math.round(value)
  if (value < 60) return Number(value.toFixed(1)) + ' 秒'
  if (seconds < 3600) return Math.floor(seconds / 60) + ' 分 ' + seconds % 60 + ' 秒'
  return Math.floor(seconds / 3600) + ' 小时 ' + Math.floor((seconds % 3600) / 60) + ' 分'
}
