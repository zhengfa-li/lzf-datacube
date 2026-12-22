import { useCallback, useEffect, useRef, useState } from 'react'

export interface Entity {
  id: number
  addedTime: string
  lastModifiedTime: string
}
export interface Project extends Entity {
  name: string
  description: string
}
export interface Source extends Project {
  projectId: number
  dbType: 'MYSQL' | 'POSTGRESQL'
  schemaName: string
  host: string
  port: number
  databaseName: string
  username: string
}
export const dbLabel = (s: Source) => s.dbType === 'POSTGRESQL' ? 'PostgreSQL' : 'MySQL'
export const databaseLabel = (s: Source) => s.dbType === 'POSTGRESQL'
  ? s.databaseName + '.' + (s.schemaName || 'public') : s.databaseName
export interface Layer extends Project {
  projectId: number
  code: string
  sortOrder: number
}
export interface Asset extends Project {
  projectId: number
  sourceId: number
  tableName: string
  layerId: number
}
export interface Column {
  name: string
  type: string
  nullable: boolean
  primaryKey: boolean
  comment: string
  hasDefault: boolean
}
export interface Mapping {
  source: string
  target: string
}
export interface SqlIssue {
  level: 'BLOCKING' | 'RISK' | 'INFO'
  message: string
}
export interface SqlInspection {
  sourceTables: string[]
  columns: Column[]
  mappings: Mapping[]
  warnings: string[]
  issues?: SqlIssue[]
}
export interface SqlPreview {
  columns: Column[]
  rows: (string | null)[][]
  truncated: boolean
  elapsedMs: number
}
export interface Task extends Project {
  projectId: number
  configVersion: number
  sourceId: number
  sourceTable: string
  mappingMode: 'FIELD' | 'SQL'
  querySql: string
  sourceTables: string[]
  warnings: string[]
  issues?: SqlIssue[]
  targetId: number
  targetTable: string
  mappings: Mapping[]
  syncMode: 'FULL' | 'INCREMENTAL' | 'TIME'
  watermarkColumn: string
  watermark: string
  writeMode: 'insert' | 'update'
  channel: number
  splitPk?: string
  timeoutSeconds: number
  retryCount: number
  retryIntervalSeconds: number
  delayMinutes: number
  lookbackMinutes: number
  cron: string
  enabled: boolean
  nextRunTime?: string
}
export function taskSources(task: Task): string[] {
  if (task.mappingMode === 'SQL' && task.sourceTables?.length) return [...new Set(task.sourceTables)]
  return task.sourceTable ? [task.sourceTable] : []
}
export interface Run extends Entity {
  projectId: number
  taskId: number
  taskName: string
  status: 'QUEUED' | 'RUNNING' | 'RETRY_WAIT' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED'
  triggerType: 'MANUAL' | 'CRON' | 'WORKFLOW' | 'BACKFILL'
  qualityStatus?: 'PENDING' | 'PASSED' | 'BLOCKED' | 'MISSING' | 'RECHECK_FAILED' | 'RECHECKED' | 'UNAVAILABLE' | null
  configVersion?: number | null
  plannedTime?: string | null
  lowerBound?: string | null
  upperBound?: string | null
  businessDate?: string
  attempt: number
  nextRetryTime?: string
  backfillId?: number
  startTime: string
  endTime: string
  readCount: number
  writeCount: number
  errorCount: number
  message: string
  log?: string | null
}
export type RunSummary = Pick<Run, 'id' | 'taskId' | 'status' | 'startTime'> & { lastSuccessTime?: string | null }
export type Health = { ready: boolean, message: string }
export type Resource = 'projects' | 'sources' | 'assets' | 'layers' | 'tasks'
export const running = (run: Pick<Run, 'status'>) =>
  run.status === 'QUEUED' || run.status === 'RUNNING' || run.status === 'RETRY_WAIT'
export const tablePath = (id: number, table: string, type = 'columns') =>
  id && table ? '/sources/' + id + '/' + type + '?table=' + encodeURIComponent(table) : ''
export const tables = (id: number) => id ? '/sources/' + id + '/tables' : ''

export function reason(error: unknown) {
  if (error instanceof TypeError) return '无法连接 datax.api，请检查 API 服务。'
  return error instanceof Error ? error.message : '操作失败，请稍后重试。'
}

export async function request<T>(path: string, method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
  const res = await fetch('/api' + path, {
    method, signal,
    headers: body == null ? undefined : { 'Content-Type': 'application/json' },
    body: body == null ? undefined : JSON.stringify(body),
  })
  const json = await res.json().catch(() => null)
  if (!res.ok || json?.code !== 0) throw new Error(json?.message || 'datax.api 响应异常（' + res.status + '），请检查服务状态。')
  return json.data as T
}

// 地址变化时立即隐藏上一次响应，避免切换项目或数据表时串用旧数据。
export function useQuery<T>(path: string, refresh = 0, interval?: number) {
  const [result, setResult] = useState<{ path: string, data?: T, error?: string }>()
  const [revision, setRevision] = useState(0)
  const reload = useCallback(() => setRevision(v => v + 1), [])
  const [busy, setBusy] = useState(false)
  const latest = useRef(0)
  useEffect(() => {
    if (!path) {
      setResult(undefined)
      setBusy(false)
      return
    }
    const controller = new AbortController()
    const seq = ++latest.current
    let timer: number | undefined
    async function run() {
      setBusy(true)
      try {
        const data = await request<T>(path, 'GET', undefined, controller.signal)
        if (seq === latest.current && !controller.signal.aborted) setResult({ path, data })
      } catch (err) {
        if (controller.signal.aborted) return
        setResult(last => ({ path, data: last?.path === path ? last.data : undefined, error: reason(err) }))
      } finally {
        if (!controller.signal.aborted) {
          setBusy(false)
          if (interval) timer = window.setTimeout(run, interval)
        }
      }
    }
    void run()
    return () => {
      controller.abort()
      window.clearTimeout(timer)
    }
  }, [path, refresh, revision, interval])
  const current = result?.path === path ? result : undefined
  return { data: current?.data, error: current?.error, loading: !!path && !current, busy, reload }
}
