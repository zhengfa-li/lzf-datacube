import { useRef, useState } from 'react'
import { ArrowRightLeft, Bell, ChevronRight, Database, FolderKanban, Workflow, type LucideIcon } from 'lucide-react'
import { useQuery, type Health } from './api'
import { HomeAlerts } from './HomeAlerts'
import { aggregate, elapsed, rate, type HomeSummary, type RecentRun } from './operationsModel'
import { triggerLabels } from './tasks'
import { Add, Empty, ErrorBox, Grid, Loading, Status } from './ui'
import { count, date, findName, useWorkspace } from './workspace'
import './home.css'

const resources: ['projects' | 'sources' | 'tasks' | 'workflows', string, LucideIcon][] = [
  ['projects', '工作空间', FolderKanban], ['sources', '数据源', Database],
  ['tasks', '同步任务', ArrowRightLeft], ['workflows', '工作流', Workflow],
]

function ResourceStats({ data, pending }: { data: HomeSummary, pending: () => void }) {
  return <div className="stats home-stats">
    {resources.map(([key, label, Icon], i) =>
      <div key={key} className="card stat">
        <span className={'tile tint-' + i}><Icon size={20} /></span>
        <span>{label}<b>{count(data[key])}</b></span>
      </div>)}
    <button className="card stat" onClick={pending}>
      <span className="tile"><Bell size={20} /></span>
      <span>待处理告警<b className={data.openCount ? 'home-error' : ''}>{count(data.openCount)}</b></span>
      <ChevronRight className="stat-arrow" size={15} />
    </button>
  </div>
}

function Trends({ days }: Pick<HomeSummary, 'days'>) {
  const today = aggregate(days.slice(-1))
  const max = Math.max(1, ...days.map(d => d.succeeded + d.failed))
  return <section className="card summary">
    <div className="home-kpis">
      <span>今日运行<b>{count(today.total)}</b></span>
      <span>今日成功<b>{count(today.succeeded)}</b></span>
      <span>今日失败<b className={today.failed ? 'home-error' : ''}>{count(today.failed)}</b></span>
      <span title="成功次数 ÷（成功次数 + 失败次数）">今日成功率<b>{rate(today.successRate)}</b></span>
    </div>
    <div className="row"><h3>近 7 天运行趋势</h3><div className="legend"><span>成功</span><span>失败</span></div></div>
    <div className="bars">{days.map(({ date, succeeded, failed }) =>
      <div className="day" key={date} title={date + ' 成功 ' + succeeded + ' 次，失败 ' + failed + ' 次'}>
        <small>{succeeded + failed}</small>
        <i className="bar fail" style={{ height: 105 * failed / max }} />
        <i className="bar" style={{ height: 105 * succeeded / max }} />
        <small>{date.slice(5).replace('-', '/')}</small>
      </div>)}</div>
    <small>按同步任务启动日统计，成功率只计成功和失败的实例。</small>
  </section>
}

function Capacity({ label, value, limit }: { label: string, value?: number, limit?: number }) {
  return <div className="home-capacity">
    <span>{label}</span>
    {value != null && limit != null
      ? <progress aria-label={label} value={value} max={limit || 1} />
      : <span />}
    <span>{value ?? '—'} / {limit ?? '—'}</span>
  </div>
}

function Executor({ health }: { health?: Health }) {
  return <>
    <div className="row">
      <h3>执行器 <small>全局</small></h3>
      <span className={'badge dot ' + (health?.ready ? 'SUCCEEDED' : 'FAILED')}>
        {health?.ready ? '已就绪' : '未就绪'}
      </span>
    </div>
    {!health?.ready && <p className="home-error" role="alert">{health?.message || '无法获取执行服务状态'}</p>}
    <Capacity label="并发占用" value={health?.running} limit={health?.parallelism} />
    <Capacity label="队列占用" value={health?.queued} limit={health?.queueCapacity} />
  </>
}

function Current({ data }: { data: HomeSummary }) {
  return <section className="card summary">
    <h3>当前任务实例 <small>含跨日运行</small></h3>
    <div className="home-kpis">
      <span>运行中<b>{count(data.running)}</b></span>
      <span>排队中<b>{count(data.queued)}</b></span>
      <span>等待重试<b>{count(data.retryWait)}</b></span>
      <span>待核对<b>{count(data.unknown)}</b></span>
    </div>
    <Executor health={data.health} />
  </section>
}

function Recent({ path, version }: { path: string, version: number }) {
  const { projects, selectProject } = useWorkspace()
  const runs = useQuery<RecentRun[]>(path, version, 30000)
  return <section className="card op-records">
    <div className="toolbar"><h3>最近运行</h3><small>最近启动的 10 个同步任务实例</small></div>
    <ErrorBox message={runs.error} retry={runs.reload} />
    {runs.loading ? <Loading /> : runs.data && <Grid
      headers={['所属工作空间', '同步任务', '触发方式', '开始时间', '耗时', '状态', '操作']}
      empty={!runs.data.length && <Empty>暂无运行记录</Empty>}>
      {runs.data.map(run => <tr key={run.id}>
        <td>{findName(projects, run.projectId)}</td>
        <td><strong className="clip" title={run.taskName}>{run.taskName}</strong><small className="sub">#{run.id}</small></td>
        <td>{triggerLabels[run.triggerType] ?? run.triggerType}</td>
        <td>{date(run.startTime)}</td>
        <td>{elapsed(run)}</td>
        <td><Status run={run} /></td>
        <td><button className="link" onClick={() => selectProject(run.projectId, { kind: 'log', id: run.id })}>
          查看日志</button></td>
      </tr>)}
    </Grid>}
  </section>
}

export function Home({ version }: { version: number }) {
  const { projects, show } = useWorkspace()
  const [scope, select] = useState(0)
  const [pendingView, openPending] = useState(0)
  const alerts = useRef<HTMLElement>(null)
  const projectId = projects.find(p => p.id === scope)?.id
  const query = projectId ? '?projectId=' + projectId : ''
  const summary = useQuery<HomeSummary>('/home/summary' + query, version, 30000)
  const data = summary.data
  function pending() {
    // 数字覆盖全部待处理告警，点入时一并清空日期、类型和搜索条件。
    openPending(n => n + 1)
    alerts.current?.scrollIntoView({ block: 'start' })
  }
  return <div className="home">
    <div className="page-title">
      <div><h1>运行总览</h1><p>按 UTC+8 统计，每 30 秒刷新。</p></div>
      {projects.length ? <label>统计范围
        <select aria-label="首页工作空间筛选" value={projectId ?? 0} onChange={e => select(Number(e.target.value))}>
          <option value={0}>全部工作空间</option>
          {projects.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
        </select>
      </label> : <Add click={() => show({ kind: 'projects' })}>新建工作空间</Add>}
    </div>
    <ErrorBox message={summary.error} retry={summary.reload} />
    {summary.loading ? <Loading /> : data && <>
      <ResourceStats data={data} pending={pending} />
      <div className="overview-grid"><Trends days={data.days} /><Current data={data} /></div>
    </>}
    <section className="card op-records" ref={alerts}>
      <HomeAlerts key={pendingView} version={version} projectId={projectId} pending={pendingView > 0} />
    </section>
    <Recent path={'/home/runs' + query} version={version} />
  </div>
}
