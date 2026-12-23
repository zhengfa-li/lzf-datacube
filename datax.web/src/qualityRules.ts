import type { Run, Task } from './api'

const qualityLabels = {
  PENDING: '强规则检测中', PASSED: '强规则通过', BLOCKED: '强规则未通过', MISSING: '强规则结果缺失',
  RECHECK_FAILED: '强规则复检未通过', RECHECKED: '强规则复检通过', UNAVAILABLE: '规则快照不可用',
}

export function qualityLabel(run: Pick<Run, 'qualityStatus' | 'qualityPending'>) {
  if (run.qualityPending && run.qualityStatus !== 'PENDING') return '质量检测中'
  return run.qualityStatus ? qualityLabels[run.qualityStatus] : ''
}

export function canRecheck(run: Run) {
  return run.status === 'SUCCEEDED' && !run.qualityPending && !run.backfillId && (run.triggerType === 'MANUAL' || run.triggerType === 'CRON')
    && (run.qualityStatus === 'BLOCKED' || run.qualityStatus === 'MISSING' || run.qualityStatus === 'RECHECK_FAILED')
}

export const metrics = {
  ROW_COUNT: '行数', NULL_COUNT: '空值数', DUPLICATE_COUNT: '重复值数', SUM: '金额合计',
}
export const comparisons = { EQ: '=', GE: '≥', LE: '≤', GT: '>', LT: '<' }
export const differences = { DA: '绝对差值 ≤', DP: '差异率 ≤' }
export const reconciles = (value: string): value is keyof typeof differences => value === 'DA' || value === 'DP'
export const scope = {
  ROW_COUNT: '统计检测范围内的有效行数。',
  NULL_COUNT: '只统计 SQL NULL，空字符串不计入。',
  DUPLICATE_COUNT: '忽略 NULL。每个值保留第一条，其余计为重复。例如相同值出现 3 次，重复值数为 2。',
  SUM: '合计数值字段，忽略 NULL。没有可合计的值时按 0 计算。',
}
export type Metric = keyof typeof metrics
export interface RuleInput {
  metric: Metric
  columnName: string
  comparison: keyof typeof comparisons | keyof typeof differences
  threshold: string
  enabled: boolean
  dateColumn: string
  strongRule: boolean
  sourceTable?: string
  sourceColumn?: string
  sourceDateColumn?: string
  windowed?: boolean
}
export function windowTarget(task: Task) {
  if (task.mappingMode !== 'FIELD' || !task.watermarkColumn || (task.sourceTables && task.sourceTables.length !== 1)
    || (task.syncMode !== 'INCREMENTAL' && task.syncMode !== 'TIME')) return ''
  const matches = task.mappings.filter(m => m.source === task.watermarkColumn)
  const field = matches.length === 1 ? matches[0]?.target : ''
  return field && task.mappings.filter(m => m.target === field).length === 1 ? field : ''
}
export function initialRule(metric: Metric): RuleInput {
  return {
    metric, columnName: '', threshold: metric === 'ROW_COUNT' ? '1' : '0', enabled: true,
    dateColumn: '', strongRule: false,
    comparison: metric === 'ROW_COUNT' || metric === 'SUM' ? 'GE' : 'EQ',
  }
}
export function changeMetric(rule: RuleInput, metric: Metric): RuleInput {
  const { dateColumn, strongRule, enabled } = rule
  return { ...initialRule(metric), dateColumn, strongRule, enabled }
}
export function rulePayload(rule: RuleInput, enabled = rule.enabled): RuleInput {
  const { metric, columnName, dateColumn, comparison, threshold, strongRule } = rule
  const base = { metric, columnName, dateColumn, comparison, threshold: threshold.trim(), strongRule, enabled }
  if (!reconciles(comparison)) return base
  const source = { sourceTable: rule.sourceTable, sourceColumn: rule.sourceColumn || '' }
  return rule.windowed ? { ...base, ...source, windowed: true, dateColumn: '', sourceDateColumn: '' }
    : { ...base, ...source, sourceDateColumn: dateColumn ? rule.sourceDateColumn : '' }
}
// 使用十进制字符串传递金额与位数较多的计数，避免转换成 JS 浮点数。
export function thresholdError(metric: Metric, threshold: string, comparison?: RuleInput['comparison'], sourceColumn?: string) {
  if (comparison === 'DP' || (comparison === 'DA' && (metric === 'SUM' || sourceColumn))) {
    return /^\d{1,38}(?:\.\d{1,18})?$/.test(threshold.trim()) ? '' : '请输入非负差异阈值，最多 38 位整数、18 位小数'
  }
  if (metric === 'SUM') {
    return /^-?\d{1,38}(?:\.\d{1,18})?$/.test(threshold.trim()) ? '' : '请输入金额，最多 38 位整数、18 位小数'
  }
  return /^\d{1,38}$/.test(threshold.trim()) ? '' : '请输入 1 至 38 位非负整数'
}
export const amountColumn = (type: string) =>
  /^(tinyint|smallint|mediumint|integer|int[248]?|bigint|decimal|numeric|float[48]?|double(?: precision)?|real)(?:\(\d+(?:,\s*-?\d+)?\))?(?: unsigned)?(?: zerofill)?$/i.test(type)
