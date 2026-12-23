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
  endpointKey?: string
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
export const statusLabel = {
  SUCCEEDED: '成功', FAILED: '失败', CANCELLED: '已取消', RUNNING: '运行中', QUEUED: '排队中',
  RETRY_WAIT: '等待重试', UNKNOWN: '待核对',
}
export interface Run extends Entity {
  projectId: number
  taskId: number
  taskName: string
  status: keyof typeof statusLabel
  triggerType: 'MANUAL' | 'CRON' | 'WORKFLOW' | 'BACKFILL'
  qualityPending?: boolean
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
export type RunSummary = Pick<Run, 'id' | 'taskId' | 'status' | 'startTime' | 'qualityPending'> & {
  lastSuccessTime?: string | null
  attempt?: number
  nextRetryTime?: string | null
}
export interface Health {
  ready: boolean
  message: string
  running?: number
  queued?: number
  parallelism?: number
  queueCapacity?: number
}
export type Resource = 'projects' | 'sources' | 'assets' | 'layers' | 'tasks'
export const running = (run: Pick<Run, 'status'>) =>
  run.status === 'QUEUED' || run.status === 'RUNNING' || run.status === 'RETRY_WAIT'
export const checkingQuality = (run: Pick<Run, 'qualityPending' | 'qualityStatus'>) =>
  !!run.qualityPending || run.qualityStatus === 'PENDING'
export const occupied = (run: Pick<Run, 'status' | 'qualityStatus' | 'qualityPending'>) =>
  running(run) || run.status === 'UNKNOWN' || checkingQuality(run)
export const tablePath = (id: number, table: string, type = 'columns') =>
  id && table ? '/sources/' + id + '/' + type + '?table=' + encodeURIComponent(table) : ''
export const tables = (id: number) => id ? '/sources/' + id + '/tables' : ''

export function reason(error: unknown) {
  if (error instanceof TypeError) return '无法连接 datax.api，请检查 API 服务。'
  return error instanceof Error ? error.message : '操作失败，请稍后重试。'
}

// CSRF 令牌只在当前页面内存中保存。登录后会话已更新，须重新领取令牌。
let csrfToken = ''
export const authEvents = new EventTarget()

export async function currentUser(signal?: AbortSignal) {
  const current = await request<{ username: string | null, csrfToken: string }>('/auth/current', 'GET', undefined, signal)
  if (!current.csrfToken) throw new Error('未获取到登录凭据，请刷新页面。')
  if (!signal?.aborted) csrfToken = current.csrfToken
  return current.username
}

export async function login(username: string, password: string) {
  if (!csrfToken) await currentUser()
  await request('/auth/login', 'POST', new URLSearchParams({ username, password }))
  csrfToken = ''
  const user = await currentUser()
  if (!user) throw new Error('登录未生效，请检查浏览器是否允许 Cookie。')
  return user
}

export async function logout() {
  const token = csrfToken
  await request('/auth/logout', 'POST')
  if (token === csrfToken) clearSession('logout')
}

export function clearSession(event: 'logout' | 'expired' = 'expired') {
  csrfToken = ''
  authEvents.dispatchEvent(new Event(event))
}

export async function request<T>(path: string, method = 'GET', body?: unknown, signal?: AbortSignal): Promise<T> {
  const token = csrfToken
  const headers = new Headers()
  if (method !== 'GET') {
    if (!token) throw new Error('请先登录。')
    headers.set('X-CSRF-TOKEN', token)
  }
  const form = body instanceof URLSearchParams
  if (!form && body != null) headers.set('Content-Type', 'application/json')
  const res = await fetch('/api' + path, {
    method, signal, headers,
    body: form ? body : body == null ? undefined : JSON.stringify(body),
  })
  // 只响应当前会话的失效通知。取消轮询和旧请求的迟到响应不能登出新会话。
  if ((res.status === 403 || (res.status === 401 && path !== '/auth/login')) &&
      token && token === csrfToken && !signal?.aborted) {
    clearSession()
    throw new Error('登录已失效，请重新登录。')
  }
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
