import { useRef, useState } from 'react'
import {
  Activity, AlertTriangle, Bell, Check, ChevronLeft, ChevronRight, CircleCheck, Clock3, LoaderCircle, RefreshCw,
} from 'lucide-react'
import { reason, request, useQuery } from './api'
import { Empty, ErrorBox, Grid, Loading } from './ui'
import { HistoryDate, HistoryPager, HistorySearch, useHistory } from './History'
import type { HistoryPage } from './historyModel'
import { MissedBackfill } from './Schedule'
import { count, date, useWorkspace } from './workspace'
import {
  aggregate, duration, kinds, shanghaiToday, shiftMonth, weekdayOffset,
  type Alert, type Day, type InstanceRef, type OperationsData, type Problem,
} from './operationsModel'
import './operations.css'

type Selection = { days: Day[], selected: string, select: (value: string) => void }
const rate = (value: number | null) => value == null ? '—' : Number(value.toFixed(1)) + '%'
const weekdays = ['一', '二', '三', '四', '五', '六', '日']

function Calendar({ days, selected, select, month, today }: Selection & { month: string, today: string }) {
  const focus = days.find(d => d.date === selected)
  const stats = aggregate(focus ? [focus] : days)
  return <section className="card op-panel">
    <div className="row">
      <h3>运维日历</h3>
      {focus ? <button className="link" onClick={() => select('')}>查看全月</button> :
        <small>点击日期筛选异常记录</small>}
    </div>
    <div className="op-calendar">
      {weekdays.map(label => <small key={label}>{label}</small>)}
      {days.map((day, i) => {
        const tip = day.date + ' · 共 ' + day.total + ' 次，成功 ' + day.succeeded +
          '，失败 ' + day.failed + '，进行中 ' + day.running + '，取消 ' + day.cancelled
        return <button key={day.date} className={day.failed ? 'bad' : day.total ? 'has' : ''}
          style={i === 0 ? { gridColumnStart: weekdayOffset(month) + 1 } : undefined}
          title={tip} aria-label={tip} aria-pressed={day.date === selected} aria-current={day.date === today ? 'date' : undefined}
          onClick={() => select(day.date)}>
          <span>{Number(day.date.slice(-2))}</span>
          <small>{day.failed ? day.failed + ' 失败' : day.total ? count(day.total) + ' 次' : ''}</small>
        </button>
      })}
    </div>
    <div className="op-breakdown">
      <strong>{focus ? focus.date.slice(5) : '本月合计'}</strong>
      <span>成功 {count(stats.succeeded)}</span><span>失败 {count(stats.failed)}</span>
      <span>进行中 {count(stats.running)}</span><span>取消 {count(stats.cancelled)}</span>
    </div>
  </section>
}

function Trend({ days, selected, select }: Selection) {
  const [mode, switchMode] = useState<'time' | 'rate'>('time')
  const [hover, highlight] = useState('')
  const seconds = mode === 'time'
  const values = days.map(day => {
    const stats = aggregate([day])
    return seconds ? stats.averageSeconds : stats.successRate
  })
  const max = seconds ? Math.max(1, ...values.map(v => Math.ceil(v ?? 0))) : 100
  const format = seconds ? duration : rate
  const active = hover || selected
  const index = days.findIndex(d => d.date === active)
  const point = (i: number) => (i + .5) * 100 / days.length
  const label = (i: number) => (days[i]?.date ?? '').slice(5) + ' · ' + format(values[i] ?? null)
  // 缺少已完成实例的日期留空，不将无数据当成零耗时或零成功率。
  const path = values.map((v, i) => v === null ? '' :
    (values[i - 1] == null ? 'M' : 'L') + point(i) + ',' + (100 - v / max * 100)).join(' ')
  return <section className="card op-panel">
    <div className="row">
      <h3>运行趋势</h3>
      <div className="op-switch" role="group" aria-label="趋势指标">
        <button aria-pressed={seconds} onClick={() => switchMode('time')}>平均耗时</button>
        <button aria-pressed={!seconds} onClick={() => switchMode('rate')}>成功率</button>
      </div>
    </div>
    {!path.trim() ? <Empty>当月暂无成功或失败的任务实例</Empty> : <>
      <div className="op-chart-caption">{index >= 0 ? label(index) : '按天统计 · 选择日期查看详情'}</div>
      <div className="op-chart">
        {[0, 1, 2, 3, 4].map(i => <div className="op-axis" key={i} style={{ bottom: i * 25 + '%' }}>
          <small>{Number((max * i / 4).toFixed(2))}{seconds ? 's' : '%'}</small>
        </div>)}
        <svg aria-hidden="true" viewBox="0 0 100 100" preserveAspectRatio="none">
          <path d={path} vectorEffect="non-scaling-stroke" stroke="#3874ee" strokeWidth="2" strokeLinejoin="round" fill="none" />
        </svg>
        {days.map((d, i) => {
          const value = values[i]
          return <button key={d.date} aria-label={label(i)} onClick={() => select(d.date)}
            onMouseEnter={() => highlight(d.date)} onMouseLeave={() => highlight('')}
            onFocus={() => highlight(d.date)} onBlur={() => highlight('')}
            aria-pressed={selected === d.date}>
            {value != null && <i style={{ bottom: value / max * 100 + '%' }} />}
            {(i % 5 === 0 || i === days.length - 1 && i % 5 >= 3) && <small>{d.date.slice(-2)}</small>}
          </button>
        })}
      </div>
    </>}
    <small className="op-definition">{seconds ? '平均耗时统计成功、失败实例，按实例数加权。' :
      '成功率按成功次数除以成功与失败次数之和计算。'}</small>
  </section>
}

function LogLink({ item }: { item: InstanceRef }) {
  const { show, navigate } = useWorkspace()
  if (!item.runId) return null
  const task = item.objectType === 'TASK'
  return <button className="link" onClick={() => task ? show({ kind: 'log', id: item.runId }) : navigate('workflows', item.runId)}>
    {task ? '查看日志' : '查看工作流'}</button>
}

function Target({ item }: { item: InstanceRef }) {
  return <><strong className="clip" title={item.name}>{item.name}</strong>
    <small className="sub">{item.objectType === 'TASK' ? '同步任务' : '工作流'}
      {item.runId ? ' · 实例 #' + item.runId : ' · 未生成实例'}</small></>
}

function Failures({ month, selected, clear, version }: {
  month: string, selected: string, clear: () => void, version: number
}) {
  const { projectId } = useWorkspace()
  const [query, search] = useState('')
  const [type, choose] = useState('')
  const list = useHistory<HistoryPage<Problem>>('/operations/exceptions',
    { projectId, month, date: selected, type, query }, version, 15000)
  return <>
    <div className="toolbar">
      <HistorySearch set={search} placeholder="搜索名称、实例编号或异常信息" />
      <select aria-label="筛选异常对象" value={type} onChange={e => choose(e.target.value)}>
        <option value="">全部对象</option><option value="TASK">同步任务</option><option value="WORKFLOW">工作流</option>
      </select>
      {selected && <button className="link" onClick={clear}>{selected} ×</button>}
      <HistoryPager data={list.data} go={list.go} />
    </div>
    <ErrorBox message={list.error} retry={list.reload} />
    {list.loading ? <Loading /> : list.data && <Grid headers={['异常对象', '开始时间', '异常信息', '操作']}
      empty={!list.data.total && <Empty>当前筛选范围内没有异常记录</Empty>}>
      {list.data.rows.map(r => <tr key={r.objectType + r.runId}>
        <td><Target item={r} /></td><td>{date(r.startTime)}</td>
        <td className="op-message">{r.message || '运行失败'}</td>
        <td><LogLink item={r} /></td>
      </tr>)}
    </Grid>}
  </>
}

function Alerts({ version, reload }: { version: number, reload: () => void }) {
  const { projectId, notify } = useWorkspace()
  const [kind, choose] = useState('')
  const [status, filter] = useState('')
  const [query, search] = useState('')
  const [day, setDay] = useState('')
  const [busy, setBusy] = useState<number>()
  const [error, setError] = useState('')
  const list = useHistory<HistoryPage<Alert>>('/operations/alerts',
    { projectId, kind, handled: status ? status === 'done' : undefined, date: day, query }, version, 15000)

  async function handle(id: number) {
    if (busy != null) return
    setBusy(id)
    setError('')
    try {
      await request<Alert>('/alerts/' + id + '/handling?projectId=' + projectId, 'PUT')
      notify('已标记为已处理')
      reload()
    } catch (err) {
      setError(reason(err))
    } finally {
      setBusy(undefined)
    }
  }

  return <>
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
      <small>待处理优先，跨月显示</small>
      <HistoryPager data={list.data} go={list.go} />
    </div>
    <ErrorBox message={error} />
    <ErrorBox message={list.error} retry={list.reload} />
    {list.loading ? <Loading /> : list.data && <Grid headers={['类型', '告警对象', '产生时间', '告警信息', '处理状态', '操作']}
      empty={!list.data.total && <Empty>没有匹配的告警</Empty>}>
      {list.data.rows.map(a => <tr key={a.id}>
        <td><span className={'badge ' + (a.kind === 'FAILED' ? 'FAILED' : 'QUEUED')}>{kinds[a.kind]}</span></td>
        <td><Target item={a} /></td>
        <td>{date(a.addedTime)}</td><td className="op-message">{a.message || '—'}</td>
        <td>{a.handled ? <><span className="ok">已处理</span><small className="sub">{date(a.handledTime)}</small></> :
          <span className="badge dot QUEUED">待处理</span>}</td>
        <td><div className="actions">{a.kind === 'MISSED' ?
          <MissedBackfill objectType={a.objectType} objectId={a.objectId} from={a.missedFrom} to={a.missedTo} /> :
          <LogLink item={a} />}
          {!a.handled && <button className="link" disabled={busy != null} onClick={() => handle(a.id)}>
            {busy === a.id ? <LoaderCircle className="spin" size={14} /> : <Check size={14} />}标记已处理</button>}
        </div></td>
      </tr>)}
    </Grid>}
  </>
}

export function Operations({ version }: { version: number }) {
  const { projectId } = useWorkspace()
  const today = shanghaiToday()
  const current = today.slice(0, 7)
  const [month, setMonth] = useState(current)
  const [selected, chooseDate] = useState('')
  const [alerts, showAlerts] = useState(false)
  const records = useRef<HTMLElement>(null)
  const [refresh, bump] = useState(0)
  const reload = () => bump(n => n + 1)
  const query = useQuery<OperationsData>('/operations?summary=true&projectId=' + projectId + '&month=' + month,
    version + refresh, 15000)
  const data = query.data
  const days = [...(data?.days ?? [])].sort((a, b) => a.date.localeCompare(b.date))
  const stats = aggregate(days)
  function select(value: string) {
    chooseDate(previous => previous === value ? '' : value)
    showAlerts(false)
  }
  function change(value: string) {
    if (!/^[1-9]\d{3}-(0[1-9]|1[0-2])$/.test(value) || value > '9998-12') return
    setMonth(value)
    chooseDate('')
  }
  return <div className="op-root">
    <div className="page-title"><div><h1>运维中心</h1>
      <p>按 UTC+8 统计任务实例，每 15 秒刷新。</p></div>
      <div className="op-month">
        <button className="icon" aria-label="上月" disabled={month === '1000-01'} onClick={() => change(shiftMonth(month, -1))}><ChevronLeft size={16} /></button>
        <input type="month" aria-label="统计月份" min="1000-01" max="9998-12" value={month} onChange={e => change(e.target.value)} />
        <button className="icon" aria-label="下月" disabled={month === '9998-12'} onClick={() => change(shiftMonth(month, 1))}><ChevronRight size={16} /></button>
        <button onClick={() => change(current)}>本月</button>
        <button title="刷新运维数据" aria-label="刷新运维数据" disabled={query.busy} onClick={reload}>
          <RefreshCw size={14} className={query.busy ? 'spin' : ''} /></button>
      </div>
    </div>
    <ErrorBox message={query.error} retry={query.reload} />
    {query.loading ? <Loading /> : data && <>
      <div className="stats">
        <div className="card stat"><span className="tile tint-0"><Activity size={20} /></span><span>月运行次数<b>{count(stats.total)}</b></span></div>
        <div className="card stat" title="成功次数 ÷（成功次数 + 失败次数）">
          <span className="tile tint-1"><CircleCheck size={20} /></span><span>月成功率<b>{rate(stats.successRate)}</b></span></div>
        <div className="card stat"><span className="tile tint-2"><Clock3 size={20} /></span>
          <span>月平均耗时<b className="op-duration">{duration(stats.averageSeconds)}</b></span></div>
        <button className="card stat" onClick={() => { showAlerts(true); records.current?.scrollIntoView({ block: 'start' }) }}>
          <span className="tile tint-3"><Bell size={20} /></span><span>项目待处理告警<b>{count(data.openCount)}</b></span>
          <ChevronRight className="stat-arrow" size={15} /></button>
      </div>
      <div className="overview-grid op-charts">
        <Calendar days={days} month={month} today={today} selected={selected} select={select} />
        <Trend days={days} selected={selected} select={select} />
      </div>
      <section className="card op-records" ref={records}>
        <div className="tabs">
          <button className={!alerts ? 'active' : ''} onClick={() => showAlerts(false)}><AlertTriangle size={15} />异常列表</button>
          <button className={alerts ? 'active' : ''} onClick={() => showAlerts(true)}>
            <Bell size={15} />运维告警{data.openCount > 0 && <span className="badge FAILED">{count(data.openCount)}</span>}
          </button>
        </div>
        {alerts ? <Alerts version={version + refresh} reload={reload} /> :
          <Failures version={version + refresh} month={month} selected={selected} clear={() => chooseDate('')} />}
      </section>
    </>}
  </div>
}
