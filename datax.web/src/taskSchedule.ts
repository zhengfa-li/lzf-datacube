import type { Column, Task } from './api'

const DAY_MS = 86_400_000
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
