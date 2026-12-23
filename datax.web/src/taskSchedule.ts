import type { Column, RunSummary, Task } from './api'

const DAY_MS = 86_400_000
export const scheduleLimit = 50

/** 批量操作只针对当前结果中的任务，保留勾选时的版本，避免后台刷新覆盖用户核对过的配置。 */
export function scheduleSelection(rows: Task[], selected: Task[], projectId: number) {
  const visible = new Set(rows.map(row => row.id))
  const targets = selected.filter(row => visible.has(row.id) && row.projectId === projectId)
  const ids = new Set(targets.map(row => row.id))
  const first = rows.slice(0, scheduleLimit)
  const all = first.length > 0 && first.every(row => ids.has(row.id))
  return { targets, ids, first, all }
}

export function copyName(name: string, tasks: Pick<Task, 'name'>[]) {
  const names = new Set(tasks.map(task => task.name))
  for (let i = 1; ; i++) {
    const suffix = ' · 副本' + (i > 1 ? ' ' + i : '')
    // 名称上限按 UTF-16 长度校验，截断时避免留下单独的高代理项。
    const candidate = name.slice(0, 80 - suffix.length).replace(/[\uD800-\uDBFF]$/, '') + suffix
    if (!names.has(candidate)) return candidate
  }
}

export function retrySummary(run: Pick<RunSummary, 'attempt' | 'nextRetryTime' | 'status'>) {
  const attempt = run.attempt || 1
  if (run.status === 'RETRY_WAIT') {
    const next = run.nextRetryTime?.replace('T', ' ').slice(0, 19)
    return '第 ' + attempt + ' 次重试' + (next ? ' · ' + next : '')
  }
  return attempt > 1 ? '第 ' + attempt + ' 次执行' : ''
}

export function waitUntil(deadline: number, now = Date.now()) {
  const time = new Date(deadline + 8 * 3_600_000).toISOString().slice(0, 19).replace('T', ' ')
  const seconds = Math.ceil((deadline - now) / 1000)
  return '等待至 ' + time + '（北京时间）' + (seconds > 0 ? ' · 剩余 ' + seconds + ' 秒' : ' · 已到期，等待调度检查')
}
// API 日期按东八区计算，避免浏览器时区和夏令时影响自然日。
export function businessYesterday(now = Date.now()) {
  return new Date(now + 8 * 3_600_000 - DAY_MS).toISOString().slice(0, 10)
}

function dateTime(value: string) {
  if (!/^[1-9]\d{3}-\d{2}-\d{2}$/.test(value)) return NaN
  const time = Date.parse(value + 'T00:00:00Z')
  return Number.isFinite(time) && new Date(time).toISOString().slice(0, 10) === value ? time : NaN
}

export function dayCount(start: string, end: string) {
  const delta = (dateTime(end) - dateTime(start)) / DAY_MS
  return Number.isFinite(delta) && delta >= 0 ? delta + 1 : 0
}

export function timeValue(value: string) {
  const normalized = value.replace('T', ' ')
  return normalized.length === 16 ? normalized + ':00' : normalized
}

export function validTime(value: string, dateOnly: boolean) {
  return Number.isFinite(dateTime(value.slice(0, 10))) &&
    /^ (?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d$/.test(value.slice(10)) &&
    (!dateOnly || value.endsWith(' 00:00:00'))
}

export const integerType = (type: string) => /^(?:(tiny|small|medium|big)?int|integer|int[248]|(?:small|big)?serial)\b/i.test(type)

// DataX 原生分片键使用无引号的字段名。来源主键变更后，需用户重新选择。
export function singleIntegerKey(columns: Column[], postgres: boolean) {
  const keys = columns.filter(column => column.primaryKey)
  const key = keys[0]
  if (keys.length !== 1 || !key || !integerType(key.type)) return ''
  const plain = postgres ? /^[a-z_][a-z0-9_]{0,62}$/ : /^[a-zA-Z_][a-zA-Z0-9_]{0,63}$/
  return plain.test(key.name) ? key.name : ''
}

export const timeType = (type: string) =>
  /^(?:date|datetime(?:\([0-6]\))?|timestamp(?:\([0-6]\))?(?: without time zone)?)$/i.test(type)
// 与服务端日期替换保持一致，仅将独立日期变量作为补数依据。
const sqlDate = /(?:^|[^\w`"'])('?)\$\{(?:bizdate|today|month_start|next_day)\}\1(?![\w`"'])/
export const canBackfill = (task: Task) => task.writeMode === 'update' && (task.syncMode === 'TIME' ||
  (task.mappingMode === 'SQL' && sqlDate.test(task.querySql)))
