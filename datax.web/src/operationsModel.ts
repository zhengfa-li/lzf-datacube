import type { Health, Run } from './api'
import type { ProjectTarget } from './workspace'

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
  status: 'FAILED' | 'UNKNOWN'
  startTime: string
}
export interface Alert extends InstanceRef {
  id: number
  projectId: number
  kind: keyof typeof kinds
  missedFrom?: string
  missedTo?: string
  handled: boolean
  addedTime: string
  handledTime?: string
}
export interface OperationsData {
  days: Day[]
}
export interface HomeSummary extends OperationsData {
  projects: number
  sources: number
  tasks: number
  workflows: number
  openCount: number
  running: number
  queued: number
  retryWait: number
  unknown: number
  health?: Health
}
export type RecentRun = Pick<Run, 'id' | 'taskName' | 'projectId' | 'triggerType' | 'status' | 'startTime'> & {
  endTime?: string | null
}
export const kinds = {
  FAILED: '运行失败', UNKNOWN: '待核对', TIMEOUT: '运行超时', EMPTY: '空数据', QUALITY: '数据质量',
  MISSED: '调度漏跑', SCHEMA: '结构变更', DEPENDENCY: '外部上游未就绪',
}

export function alertTarget(alert: Alert): ProjectTarget | undefined {
  const { objectType, objectId, runId, missedFrom, missedTo } = alert
  if (alert.kind === 'MISSED' && missedFrom && missedTo && objectId) {
    return { kind: 'missed', objectType, objectId, from: missedFrom, to: missedTo }
  }
  if (runId) return { kind: objectType === 'TASK' ? 'log' : 'workflow-run', id: runId }
  return undefined
}

export const handlingPath = (alert: Alert) => '/alerts/' + alert.id + '/handling?projectId=' + alert.projectId
export const rate = (value: number | null) => value == null ? '—' : Number(value.toFixed(1)) + '%'

// API 返回 UTC+8 本地时间。浏览器的时区和夏令时不能改变实例耗时。
export function elapsed(run: RecentRun, now = Date.now()) {
  const start = Date.parse(run.startTime + '+08:00')
  const end = run.endTime ? Date.parse(run.endTime + '+08:00')
    : ['RUNNING', 'QUEUED', 'RETRY_WAIT'].includes(run.status) ? now : NaN
  return duration(end >= start ? (end - start) / 1000 : null)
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
