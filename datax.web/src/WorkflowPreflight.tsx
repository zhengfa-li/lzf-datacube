import { useQuery } from './api'
import { ErrorBox, Loading, Modal } from './ui'
import type { Workflow } from './workflowGraph'
import { useWorkflowWarnings } from './WorkflowWarnings'

interface Report {
  businessDate: string
  errors: string[]
  nodes: { taskId: number, taskName: string, errors: string[], warnings: string[] }[]
}

export function WorkflowPreflight({ flow, close }: { flow: Workflow, close: () => void }) {
  const { data, error, loading, reload } = useQuery<Report>('/workflows/' + flow.id + '/preflight')
  const { details } = useWorkflowWarnings(flow)
  return <Modal title={'运行前检查 · ' + flow.name} size="wide" onClose={close}>
    <small>按手动运行的业务日期检查已保存的配置。质量规则仅核对字段、类型和检测范围，不统计数据。检查不派发任务、不改位点。</small>
    {loading && <Loading />}
    <ErrorBox message={error} retry={reload} />
    {data && <section className="wf-preflight">
      <h3>业务日期 {data.businessDate} · 共 {data.nodes.length} 个任务 · {data.nodes.filter(n => n.errors.length).length} 个任务未通过</h3>
      {data.errors.map(issue => <ErrorBox key={issue} message={issue} />)}
      {data.nodes.map(n => <article key={n.taskId}>
        <strong>{n.errors.length ? <span className="badge FAILED">未通过</span>
          : n.warnings.length ? <span className="badge QUEUED">有提示</span>
            : <span className="badge SUCCEEDED">通过</span>}
          {n.taskName} · #{n.taskId}</strong>
        {n.errors.map((message, i) => <p className="wf-preflight-error" key={i}>{message}</p>)}
        {n.warnings.map((message, i) => <p key={i}>{message}</p>)}
      </article>)}
    </section>}
    {details}
  </Modal>
}
