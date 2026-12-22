import type { Column, Mapping, SqlIssue } from './api'

type NamedColumn = Pick<Column, 'name'>

// PostgreSQL 允许同时存在仅大小写不同的列。先精确匹配，无法唯一确定时交给用户选择。
export function sameName(left: NamedColumn[], right: NamedColumn[]): Mapping[] {
  const exact = new Set(right.map(column => column.name))
  const candidates = new Map<string, string>()
  for (const { name } of right) {
    const key = name.toLowerCase()
    candidates.set(key, candidates.has(key) ? '' : name)
  }
  const pairs: Mapping[] = []
  for (const { name: source } of left) {
    const target = exact.has(source) ? source : candidates.get(source.toLowerCase())
    if (target !== undefined) pairs.push({ source, target })
  }
  return pairs
}

// 位点可能是 BIGINT UNSIGNED，不能转换为 JavaScript 的浮点数。
export function validWatermark(value: string): boolean {
  return /^-?\d{1,20}$/.test(value.trim())
}

const lengthType = /^(?:varchar|character varying|char|character)\((\d{1,8})\)$/
const decimal = /^(?:numeric|decimal)\((\d{1,4})(?:,\s*(-?\d{1,4}))?\)(?: unsigned)?$/
const clock = /^(datetime|timestamp|time)(?:\(([0-6])\))?( (?:with|without) time zone)?$/
const precision = (m: RegExpExecArray) => Number(m[2] ?? (m[3] ? 6 : 0))

function family(type: string) {
  if (/^(bigint|smallint|tinyint|mediumint|int|decimal|numeric|double|float|real|bit|bool)/.test(type)) return 'number'
  if (/^(date|time|year)/.test(type)) return 'time'
  if (/^(char|varchar|.*text|enum|set|json)/.test(type)) return 'text'
  return type
}

// 编辑时复用已加载的列定义，不为每次调整发起请求。保存时由 API 根据实际表结构重新校验。
export function mappingIssues(left: Column[], right: Column[], mappings: Mapping[]): SqlIssue[] {
  const sources = new Map(left.map(c => [c.name, c]))
  const targets = new Map(right.map(c => [c.name, c]))
  const issues: SqlIssue[] = []
  for (const pair of mappings) {
    const source = sources.get(pair.source), target = targets.get(pair.target)
    if (!source || !target) continue
    const from = source.type.toLowerCase(), to = target.type.toLowerCase()
    const reasons: string[] = []
    if (family(from) !== family(to)) reasons.push('类型不同，请确认可转换')
    else if (from !== to) {
      const limit = lengthType.exec(to)
      if (limit && (from.endsWith('text') || from === 'character varying'
        || Number(lengthType.exec(from)?.[1]) > Number(limit[1]))) reasons.push('目标字符长度缩短，可能截断')
      const a = decimal.exec(from), b = decimal.exec(to)
      if (a && b) {
        const scale = Number(a[2] ?? 0), targetScale = Number(b[2] ?? 0)
        if (Number(a[1]) - scale > Number(b[1]) - targetScale) reasons.push('目标整数位减少，可能溢出')
        if (scale > targetScale) reasons.push('目标小数位减少，可能丢失精度')
      }
      const time = clock.exec(from), dest = clock.exec(to)
      if (time && to === 'date') reasons.push('目标 DATE 无法保留时分秒')
      if (time && dest && precision(time) > precision(dest)) reasons.push('目标时间小数秒精度降低')
    }
    if (source.nullable && !target.nullable) reasons.push('来源可空，目标要求非空')
    if (reasons.length) issues.push({ level: 'RISK', message: source.name + '（' + source.type + '） → '
      + target.name + '（' + target.type + '）' + reasons.join('，') })
  }
  return issues
}
