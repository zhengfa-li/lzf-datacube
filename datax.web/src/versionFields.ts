import type { External } from './workflowGraph'

export interface VersionSummary {
  versionNo: number
  restoredFrom?: number
  addedTime: string
}
export interface VersionField {
  field: string
  from: unknown
  to: unknown
  changed: boolean
}

const labels: Record<string, string> = {
  name: '名称', description: '说明', sourceId: '来源数据源', sourceTable: '来源表',
  targetId: '目标数据源', targetTable: '目标表', mappingMode: '映射方式', querySql: '查询 SQL',
  mappings: '字段映射', syncMode: '同步模式', watermarkColumn: '增量字段', writeMode: '写入方式',
  channel: '并发通道数', splitPk: '主键分片', timeoutSeconds: '超时秒数', retryCount: '重试次数',
  retryIntervalSeconds: '重试间隔（秒）', cron: '调度 Cron', enabled: '启用调度', nodes: '工作流节点', edges: '节点连线',
  delayMinutes: '延迟（分钟）', lookbackMinutes: '回看（分钟）',
}
const choices: Record<string, string> = {
  FIELD: '字段映射', SQL: 'SQL 映射', FULL: '全量', INCREMENTAL: '数值增量', TIME: '时间增量',
  insert: '追加写入', update: '按主键更新', START: '开始', END: '结束',
}
type Named = { id: number, name: string }
const reference = (items: Named[], id: unknown) => ((items.find(item => item.id === id)?.name || '') + ' #' + id).trim()

export const versionLabel = (field: string) => labels[field] ?? field

export function externalText(rule: External, canWait = true) {
  const wait = rule.waitMinutes && rule.waitMinutes > 0
    ? (canWait ? '，手动和定时运行最多等待 ' + rule.waitMinutes + ' 分钟' : '，本次不等待') : ''
  return (rule.policy === 'SAME_DAY' ? '同业务日' : '最近 ' + rule.hours + ' 小时（不含补数据）') +
    wait + (rule.block ? '，未就绪时阻断' : '，未就绪时告警并继续')
}

/** 旧实例可能只有上界，不能用任务当前位点补写历史。位点按字符串保留整型精度。 */
export function runWindow(run: { lowerBound?: string | null, upperBound?: string | null }) {
  const { lowerBound, upperBound } = run
  if (!upperBound) return ''
  if (!lowerBound) return '增量上界 ' + upperBound + '（起点未记录）'
  return lowerBound.includes(' ')
    ? '时间范围 [' + lowerBound + ', ' + upperBound + ')'
    : '增量位点 (' + lowerBound + ', ' + upperBound + ']'
}

export function versionText(field: string, value: unknown, sources: Named[], tasks: Named[]): string {
  if (value === null || value === undefined || value === '') return '—'
  if (field === 'sourceId' || field === 'targetId') return reference(sources, value)
  if (field === 'enabled') return value ? '是' : '否'
  if (field === 'syncMode' || field === 'writeMode' || field === 'mappingMode') {
    return choices[String(value)] ?? String(value)
  }
  if (!Array.isArray(value)) return String(value)
  if (field === 'nodes') return value.map(n => {
    const title = n.type === 'TASK' ? reference(tasks, n.taskId) : choices[n.type]
    const upstream = n.external ? ' · 外部上游 ' + reference(tasks, n.external.taskId) + ' · ' + externalText(n.external) : ''
    return n.id + ' · ' + title + ' (' + n.x + ', ' + n.y + ')' + upstream
  }).join('\n')
  if (field === 'mappings' && !value.length) return '按同名字段匹配'
  return value.map(row => row.source + ' → ' + (row.target || '未映射')).join('\n')
}
