import { CheckCircle2, GitCompareArrows, RefreshCw, TriangleAlert } from 'lucide-react'
import { request, taskSources, useQuery, type Task } from './api'
import { ErrorBox, Loading, Modal } from './ui'
import { date, findName, useWorkspace } from './workspace'
import './batch.css'

interface Check { hasBaseline: boolean, capturedAt: string, changes: string[] }

export function SchemaButton({ task }: { task: Task }) {
  const { show } = useWorkspace()
  return <button type="button" className="link" onClick={() => show({ kind: 'schema-check', task })}>
    <GitCompareArrows size={14} />结构对比</button>
}

export function SchemaCheck({ task }: { task: Task }) {
  const { sources, show } = useWorkspace()
  const check = useQuery<Check>('/tasks/' + task.id + '/schema-check')
  const result = check.data
  async function createBaseline() {
    await request('/tasks/' + task.id + '/schema-baseline', 'POST')
    check.reload()
  }
  return <Modal title={'结构对比 · ' + task.name} label="建立基线"
    submit={result && !result.hasBaseline && !check.error ? createBaseline : undefined}
    disabled={check.busy}
    actions={<button type="button" disabled={check.busy} onClick={check.reload}>
      <RefreshCw size={14} className={check.busy ? 'spin' : ''} />重新检查</button>}>
    <div className="batch-schema">
      <div><small>来源 · {findName(sources, task.sourceId)}</small><p>{taskSources(task).join('、')}</p></div>
      <div><small>目标 · {findName(sources, task.targetId)}</small><p>{task.targetTable}</p></div>
    </div>
    {check.loading && <Loading />}
    <ErrorBox message={check.error} retry={check.reload} />
    {result && !check.error && (result.hasBaseline ? <>
      <div className="toolbar plain">
        {result.changes.length ? <strong className="batch-caution"><TriangleAlert size={16} /> 有 {result.changes.length} 项需检查</strong>
          : <strong className="ok"><CheckCircle2 size={16} /> 表结构与基线一致</strong>}
        <small className="total">基线时间 {date(result.capturedAt)}</small>
      </div>
      {!!result.changes.length && <ul className="batch-differences">{result.changes.map((c, i) => <li key={i}>{c}</li>)}</ul>}
      <p className="note">运行前自动对比来源和目标的字段。兼容变更会告警，映射失效会阻止写入。请核对变更后重新保存任务以更新基线。</p>
      <button className="link" type="button" onClick={() => show({ kind: 'tasks', item: task })}>查看并编辑任务</button>
    </> : <p className="note">此任务暂无结构基线。建立后，运行前会自动检查来源和目标表的字段类型、顺序、可空性、主键及默认值变化，不改动业务表。</p>)}
  </Modal>
}
