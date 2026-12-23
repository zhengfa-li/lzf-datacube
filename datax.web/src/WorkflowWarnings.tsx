import { TriangleAlert } from 'lucide-react'
import { statusLabel, taskSources, useQuery, type RunSummary } from './api'
import { dependencyWarnings } from './lineageGraph'
import type { Graph } from './workflowGraph'
import { externalText } from './versionFields'
import { date, useWorkspace } from './workspace'

/** 展示最新状态和上次成功时间。实际就绪条件由派发时的业务窗口决定。 */
export function useWorkflowWarnings(graph?: Graph) {
  const { tasks, sources, projectId } = useWorkspace()
  const warnings = graph ? dependencyWarnings(graph, tasks, taskSources, sources) : []
  const external = warnings.some(w => w.kind === 'EXTERNAL')
  const latest = useQuery<RunSummary[]>(external ? '/runs/latest?projectId=' + projectId : '')
  const instances = new Map(latest.data?.map(r => [r.taskId, r]))
  function lastRun(id: number) {
    if (latest.loading) return '正在查询最近运行…'
    if (latest.error) return '最近运行查询失败'
    const run = instances.get(id)
    if (!run) return '暂无运行记录'
    const state = run.qualityPending ? '质量检测中' : statusLabel[run.status]
    return '最新实例 ' + state + (run.lastSuccessTime ? '，最近同步成功于 ' + date(run.lastSuccessTime) : '')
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
        {kind === 'EXTERNAL' && <>外部依赖 · 「{other.name}」读取 <code>{writer.targetTable}</code>，由工作流外的「{writer.name}」写入（{lastRun(writer.id)}）。{readiness(other.id, writer.id)}</>}
      </li>)}</ul>
    请核对后继续。系统会保留原连线，不会代为启动外部任务。
  </section> : null
  return { checking: latest.loading, details }
}
