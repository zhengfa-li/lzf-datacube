import { TriangleAlert } from 'lucide-react'
import { taskSources, useQuery, type RunSummary } from './api'
import { dependencyWarnings } from './lineageGraph'
import type { Graph } from './workflowGraph'
import { externalText } from './versionFields'
import { date, useWorkspace } from './workspace'

/** 仅在确认操作涉及外部依赖时取一次最近成功时间。查询失败仍保留风险提示。 */
export function useWorkflowWarnings(graph?: Graph) {
  const { tasks, projectId } = useWorkspace()
  const warnings = graph ? dependencyWarnings(graph, tasks, taskSources) : []
  const external = warnings.some(w => w.kind === 'EXTERNAL')
  const latest = useQuery<RunSummary[]>(external ? '/runs/latest?projectId=' + projectId : '')
  const successes = new Map(latest.data?.map(r => [r.taskId, r.lastSuccessTime]))
  function lastSuccess(id: number) {
    if (latest.loading) return '正在查询最近成功时间…'
    if (latest.error) return '最近成功时间查询失败'
    const value = successes.get(id)
    return value ? '最近成功于 ' + date(value) : '暂无成功记录'
  }
  function readiness(consumer: number, producer: number) {
    const rule = graph?.nodes.find(n => n.taskId === consumer)?.external
    return rule?.taskId === producer ? '派发前检查' + externalText(rule) + '。' : '仅提示。'
  }
  const details = warnings.length ? <section className="wf-warnings" role="status">
    <strong><TriangleAlert size={15} />依赖检查 · {warnings.length} 项提示</strong>
    <ul>{warnings.map(({ kind, writer, other }) =>
      <li key={kind + '-' + writer.id + '-' + other.id}>
        {kind === 'WRITE_WRITE' && <>并行写入 · 「{writer.name}」与「{other.name}」可能同时写入 <code>{writer.targetTable}</code>，建议串行执行。</>}
        {kind === 'WRITE_READ' && <>读写冲突 · 「{writer.name}」写入 <code>{writer.targetTable}</code> 时「{other.name}」可能同时读取，建议连线后先写后读。</>}
        {kind === 'REVERSED' && <>依赖顺序 · 「{other.name}」先读取 <code>{writer.targetTable}</code>，「{writer.name}」随后才写入，请确认是否需要旧数据。</>}
        {kind === 'EXTERNAL' && <>外部依赖 · 「{other.name}」读取 <code>{writer.targetTable}</code>，由工作流外的「{writer.name}」写入（{lastSuccess(writer.id)}）。{readiness(other.id, writer.id)}</>}
      </li>)}</ul>
    请核对后继续。系统会保留原连线，不会代为启动外部任务。
  </section> : null
  return { checking: latest.loading, details }
}
