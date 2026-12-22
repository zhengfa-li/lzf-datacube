import { useState } from 'react'
import { createPortal } from 'react-dom'
import { CalendarRange, LoaderCircle, RefreshCw } from 'lucide-react'
import { reason, request, useQuery, type Run, type Task } from './api'
import { type Workflow } from './workflowGraph'
import { businessYesterday, canBackfill, dayCount } from './taskSchedule'
import { date, useWorkspace } from './workspace'
import { ErrorBox, Field, Loading, Modal } from './ui'
import { useWorkflowWarnings } from './WorkflowWarnings'
import './Schedule.css'
import { VersionButton } from './Versions'
import { runWindow } from './versionFields'

export function RunInfo({ run }: { run: Run }) {
  const { tasks } = useWorkspace()
  const task = tasks.find(item => item.id === run.taskId)
  const window = runWindow(run)
  return <div className="schedule-info">
    {run.configVersion && task ? <VersionButton task={task} snapshot={run.configVersion} /> :
      <span>运行配置 {run.configVersion ? 'V' + run.configVersion : '未记录'}</span>}
    {run.plannedTime && <span>计划执行 {date(run.plannedTime)}</span>}
    {run.businessDate && <span>业务日期 {run.businessDate}</span>}
    {window && <span>{window}</span>}
    {run.backfillId && <span>补数据 #{run.backfillId}</span>}
    <span>第 {run.attempt || 1} 次执行</span>
    {run.status === 'RETRY_WAIT' && run.nextRetryTime && <b>下次重试 {date(run.nextRetryTime)}</b>}
  </div>
}

const states = {
  QUEUED: '排队中', RUNNING: '运行中', CANCELLING: '取消中',
  CANCELLED: '已取消', FAILED: '失败', SUCCEEDED: '成功',
}
interface Backfill {
  id: number
  startDate: string
  endDate: string
  completedDays: number
  totalDays: number
  currentDate?: string
  currentRunId?: number
  resumeOfId?: number
  continuedById?: number
  qualityBlocked?: boolean
  addedTime: string
  status: keyof typeof states
  message?: string
}
type Props = { locked?: boolean, preset?: { from: string, to: string, label: string } } & ({ task: Task } | { flow: Workflow, inspect: (id: number) => void })
const inProgress = (row: Backfill) => ['QUEUED', 'RUNNING', 'CANCELLING'].includes(row.status)

function BackfillHistory({ rows, inspect, refresh, blocked }: {
  rows: Backfill[], inspect: (id: number) => void, refresh: () => void, blocked: boolean
}) {
  const [confirm, setConfirm] = useState<number>()
  const [resumeId, setResumeId] = useState<number>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function change(id: number, action: 'resume' | 'recheck' | 'cancellation') {
    if (busy) return
    setBusy(true)
    setError('')
    try {
      await request('/backfills/' + id + '/' + action, action === 'cancellation' ? 'PUT' : 'POST')
      setResumeId(undefined)
      setConfirm(undefined)
      refresh()
    } catch (err) {
      setError(reason(err))
    } finally {
      setBusy(false)
    }
  }
  return <div className="schedule-history">
    <ErrorBox message={error} />
    {!rows.length && <p className="muted">还没有补数据记录</p>}
    {rows.map(row => <article key={row.id}>
      <div className="schedule-row">
        <strong>#{row.id}</strong>
        <span className={'badge dot ' + row.status}>{states[row.status]}</span>
        <span>{row.startDate} 至 {row.endDate}</span>
        {row.resumeOfId && <span>续跑自 #{row.resumeOfId}</span>}
        {row.continuedById && <span>已续跑至 #{row.continuedById}</span>}
        <span className="spacer" />
        {row.status === 'FAILED' && !blocked && !row.continuedById &&
          <button type="button" className="link" disabled={busy} onClick={() => setResumeId(row.id)}>
            {row.qualityBlocked ? '重新校验并继续' : '从断点继续'}</button>}
        {row.currentRunId && <button type="button" className="link" onClick={() => inspect(row.currentRunId!)}>实例 #{row.currentRunId}</button>}
        {inProgress(row) && row.status !== 'CANCELLING' && <button type="button" className="link danger"
          disabled={busy} onClick={() => setConfirm(row.id)}>取消补数据</button>}
      </div>
      <div className="schedule-row">
        <progress value={row.completedDays} max={row.totalDays || 1} aria-label="补数据进度" />
        <span>{row.completedDays} / {row.totalDays} 天</span>
        {row.currentDate && <span>业务日期 {row.currentDate}</span>}
        <small>提交于 {date(row.addedTime)}</small>
      </div>
      {row.message && <p className={row.status === 'FAILED' ? 'schedule-error' : 'muted'}>{row.message}</p>}
      {resumeId === row.id && row.status === 'FAILED' && !blocked && !row.continuedById &&
        <div className="schedule-row">
          {row.qualityBlocked ? <span>按 {row.currentDate} 原实例的强规则和范围复检，已写入的数据不会重复同步。
            {row.currentDate === row.endDate ? '通过后完成本次补数据。' : '通过后从次日继续补至 ' + row.endDate + '。'}</span> :
            <span>按当前配置新建批次，补 {row.currentDate} 至 {row.endDate}。若失败日已单独续跑成功，将从次日开始。</span>}
          <button type="button" className="link" disabled={busy} onClick={() => setResumeId(undefined)}>取消</button>
          <button type="button" className="primary" disabled={busy}
            onClick={() => change(row.id, row.qualityBlocked ? 'recheck' : 'resume')}>
            {row.qualityBlocked ? '确认复检' : '确认继续'}</button>
        </div>}
      {confirm === row.id && inProgress(row) && row.status !== 'CANCELLING' && <div className="schedule-row">
        <span>确认取消？已写入的数据不会回滚。</span>
        <button type="button" disabled={busy} className="link" onClick={() => setConfirm(undefined)}>继续运行</button>
        <button type="button" disabled={busy} className="destructive" onClick={() => change(row.id, 'cancellation')}>
          {busy && <LoaderCircle className="spin" size={14} />}确认取消</button>
      </div>}
    </article>)}
  </div>
}

function BackfillDialog({ input, close }: { input: Props, close: () => void }) {
  const { tasks, projectId, show, refresh } = useWorkspace()
  const owner = 'task' in input ? input.task : input.flow
  const isTask = 'task' in input
  const members = 'task' in input ? [input.task] : input.flow.nodes.filter(n => n.type === 'TASK')
    .map(n => tasks.find(t => t.id === n.taskId))
  const invalid = members.filter(t => !t || !canBackfill(t))
  const base = isTask ? '/tasks/' : '/workflows/'
  const key = isTask ? '&taskId=' : '&workflowId='
  const list = useQuery<Backfill[]>('/backfills?projectId=' + projectId + key + owner.id, 0, 3000)
  const [created, setCreated] = useState<Backfill>()
  const rows = list.data || []
  const records = created && !rows.some(r => r.id === created.id) ? [created, ...rows] : rows
  const latest = businessYesterday()
  const [startDate, from] = useState(input.preset?.from ?? latest)
  const [endDate, until] = useState(input.preset?.to ?? latest)
  const days = dayCount(startDate, endDate)
  const active = records.some(inProgress)
  const rangeError = !days ? '请填写完整日期范围，结束日期不能早于开始日期。'
    : endDate > latest ? '只能补到昨天（UTC+8）。' : days > 31 ? '一次最多补 31 天。' : ''
  const blocked = !!invalid.length || !!input.locked || active
  const { checking, details } = useWorkflowWarnings('flow' in input && !blocked ? input.flow : undefined)
  function update() {
    list.reload()
    refresh()
  }
  async function submit() {
    if (blocked || rangeError || list.loading || list.error || checking) return
    const result = await request<Backfill>(base + owner.id + '/backfills', 'POST', { startDate, endDate })
    setCreated(result)
    update()
  }
  function inspect(id: number) {
    close()
    if ('task' in input) show({ kind: 'log', id })
    else input.inspect(id)
  }
  return <Modal title={'补数据 · ' + owner.name} onClose={close} size="wide"
    submit={blocked ? undefined : submit} label={details ? '确认开始补数据' : '开始补数据'}
    disabled={!!rangeError || list.loading || !!list.error || checking}>
    {!!invalid.length ? <div className="note">
      需要采用插入或更新，并配置时间增量，或在 SQL 中使用内置日期参数。
      {!isTask && <p>请先调整任务 {invalid.map(t => t?.name || '已移除的任务').join('、')}</p>}
    </div> : !blocked ? <>
      {input.preset && <p className="note">{input.preset.label} · 使用当前配置按业务日期写入，不推进日常增量位点。
        {isTask && input.task.syncMode === 'TIME' ? '时间增量按完整自然日读取。' : 'SQL 按指定业务日替换日期变量。'}</p>}
      <div className="form-grid">
        <Field title="开始业务日期" required><input type="date" required value={startDate} max={latest} onChange={e => from(e.target.value)} /></Field>
        <Field title="结束业务日期" required><input type="date" required value={endDate} min={startDate} max={latest} onChange={e => until(e.target.value)} /></Field>
      </div>
      <p className="note">{rangeError || '共 ' + days + ' 天，含首尾两天，按 UTC+8 逐日执行并写入目标表。最多补 31 天，最晚至昨天。'}</p>
      {isTask && <p className="muted">当日强规则未通过时暂停后续日期，可在补数据记录中复检。弱规则仅告警。</p>}
      {details}
    </> : !active && <p className="note">已有实例正在执行，请在结束后提交补数据。</p>}
    <div className="schedule-row"><h3>补数据记录</h3><small>每 3 秒刷新</small><span className="spacer" />
      <button type="button" className="icon" aria-label="刷新补数据记录" onClick={list.reload}><RefreshCw size={15} className={list.busy ? 'spin' : ''} /></button>
    </div>
    <ErrorBox message={list.error} retry={list.reload} />
    {list.loading ? <Loading /> : <BackfillHistory rows={records} inspect={inspect} refresh={update} blocked={blocked || checking} />}
  </Modal>
}

export function BackfillButton(props: Props) {
  const [open, toggle] = useState(false)
  return <>
    <button type="button" className="link" title={props.preset?.label || '补数据和历史记录'} onClick={() => toggle(true)}>
      <CalendarRange size={14} />{props.preset?.label || '补数据'}</button>
    {open && createPortal(<BackfillDialog input={props} close={() => toggle(false)} />, document.body)}
  </>
}

/** 仅在用户查看漏调时加载工作流，日期范围由告警预填，仍需手动提交。 */
export function MissedBackfill({ objectType, objectId, from, to }: {
  objectType?: string, objectId?: number, from?: string, to?: string
}) {
  const { projectId, tasks, navigate } = useWorkspace()
  const [open, toggle] = useState(false)
  const flow = useQuery<Workflow>(open && objectType === 'WORKFLOW' ? '/workflows/' + objectId : '')
  if (!from || !to || !objectId) return null
  const preset = { from, to, label: '补跑漏调日期' }
  const close = () => toggle(false)
  const task = tasks.find(item => item.id === objectId)
  const dialog = objectType === 'TASK' && task
    ? <BackfillDialog input={{ task, preset }} close={close} />
    : flow.data && flow.data.projectId === projectId
      ? <BackfillDialog input={{ flow: flow.data, preset, inspect: id => navigate('workflows', id) }} close={close} />
      : <Modal title="补跑漏调日期" onClose={close}>
          {flow.loading ? <Loading /> : <p className="note">{flow.error || '当前项目中找不到对应的任务或工作流。'}</p>}
        </Modal>
  return <>
    <button type="button" className="link" onClick={() => toggle(true)}>补跑</button>
    {open && createPortal(dialog, document.body)}
  </>
}
