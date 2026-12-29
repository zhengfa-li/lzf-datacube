import { useState } from 'react'
import { Check, LoaderCircle } from 'lucide-react'
import { reason, request } from './api'
import { Empty, ErrorBox, Grid, Loading } from './ui'
import { HistoryDate, HistoryPager, HistorySearch, InstanceName, useHistory } from './History'
import type { HistoryPage } from './historyModel'
import { date, findName, useWorkspace } from './workspace'
import { alertTarget, handlingPath, kinds, type Alert } from './operationsModel'

function Inspect({ alert }: { alert: Alert }) {
  const { selectProject } = useWorkspace()
  const target = alertTarget(alert)
  if (!target) return null
  const label = target.kind === 'missed' ? '补跑' : target.kind === 'log' ? '查看日志' : '查看工作流'
  return <button className="link" onClick={() => selectProject(alert.projectId, target)}>{label}</button>
}

export function HomeAlerts({ version, projectId, pending }: {
  version: number, projectId?: number, pending: boolean
}) {
  const { projects, notify, refresh } = useWorkspace()
  const [kind, choose] = useState('')
  const [status, filter] = useState(pending ? 'pending' : '')
  const [query, search] = useState('')
  const [day, setDay] = useState('')
  const [busy, setBusy] = useState<number>()
  const [error, setError] = useState('')
  const list = useHistory<HistoryPage<Alert>>('/home/alerts',
    { projectId, kind, handled: status ? status === 'done' : undefined, date: day, query }, version, 30000, 10)

  async function handle(alert: Alert) {
    if (busy != null) return
    setBusy(alert.id)
    setError('')
    try {
      await request<Alert>(handlingPath(alert), 'PUT')
      notify('已标记为已处理')
      refresh()
    } catch (err) {
      setError(reason(err))
    } finally {
      setBusy(undefined)
    }
  }

  return <>
    <div className="toolbar"><h3>运维告警</h3><small>待处理优先，包含历史告警</small></div>
    <div className="toolbar">
      <HistorySearch set={search} placeholder="搜索名称、实例编号或告警信息" />
      <select aria-label="告警类型" value={kind} onChange={e => choose(e.target.value)}>
        <option value="">全部类型</option>
        {Object.entries(kinds).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
      </select>
      <select aria-label="处理状态" value={status} onChange={e => filter(e.target.value)}>
        <option value="">全部状态</option><option value="pending">待处理</option><option value="done">已处理</option>
      </select>
      <HistoryDate label="产生日期" value={day} set={setDay} />
      <HistoryPager data={list.data} go={list.go} />
    </div>
    <ErrorBox message={error} />
    <ErrorBox message={list.error} retry={list.reload} />
    {list.loading ? <Loading /> : list.data && <Grid headers={['类型', '所属工作空间', '告警对象', '产生时间', '告警信息', '处理状态', '操作']}
      empty={!list.data.total && <Empty>没有匹配的告警</Empty>}>
      {list.data.rows.map(a => <tr key={a.id}>
        <td><span className={'badge ' + (a.kind === 'FAILED' ? 'FAILED' : 'QUEUED')}>{kinds[a.kind]}</span></td>
        <td>{findName(projects, a.projectId)}</td>
        <td><InstanceName item={a} /></td>
        <td>{date(a.addedTime)}</td><td className="op-message">{a.message || '—'}</td>
        <td>{a.handled ? <><span className="ok">已处理</span><small className="sub">{date(a.handledTime)}</small></> :
          <span className="badge dot QUEUED">待处理</span>}</td>
        <td><div className="actions"><Inspect alert={a} />
          {!a.handled && <button className="link" disabled={busy != null} onClick={() => handle(a)}>
            {busy === a.id ? <LoaderCircle className="spin" size={14} /> : <Check size={14} />}标记已处理</button>}
        </div></td>
      </tr>)}
    </Grid>}
  </>
}
