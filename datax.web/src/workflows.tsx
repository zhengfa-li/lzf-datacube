import { useEffect, useState } from 'react'
import {
  ArrowLeft, ArrowRight, ArrowRightLeft, Check, ChevronRight, CircleStop, Clock, GitBranch,
  GripVertical, History, LayoutGrid, LoaderCircle, Play, Plus, Redo2, Save, Trash2, Undo2, Workflow as FlowIcon,
} from 'lucide-react'
import { reason, request, taskSources, useQuery, type Run } from './api'
import { dependencyWarnings, type DependencyWarning } from './lineageGraph'
import { externalText } from './versionFields'
import { count, date, estimatedWrites, matches, useWorkspace } from './workspace'
import { Add, Empty, ErrorBox, Field, Grid, Loading, SearchBox } from './ui'
import { FlowStatus, WorkflowCanvas } from './workflowCanvas'
import { WorkflowPreflight } from './WorkflowPreflight'
import { BackfillButton, RunInfo } from './Schedule'
import { CronFields } from './CronFields'
import { waitUntil } from './taskSchedule'
import { duration } from './operationsModel'
import { qualityLabel } from './qualityRules'
import { VersionButton } from './Versions'
import { HistoryDate, HistoryPager, useHistory } from './History'
import type { HistoryPage } from './historyModel'
import {
  MAX_NODES, TASK_DRAG, addTask, arrange, blankGraph, graphIssue, nodeTitle, sequence,
  type External, type FlowNode, type Graph, type Workflow, type WorkflowRun, type WorkflowRunSummary,
} from './workflowGraph'
import './workflows.css'

const HISTORY_LIMIT = 40

type Screen =
  | { page: 'list' }
  | { page: 'edit', flow?: Workflow }
  | { page: 'history', id: number, name: string, runId?: number, flow?: Workflow }

function active(run?: Pick<WorkflowRun, 'status'>) {
  return run?.status === 'RUNNING' || run?.status === 'CANCELLING'
}

function TaskPalette({ graph, add }: { graph: Graph, add: (id: number) => void }) {
  const { tasks, show } = useWorkspace()
  const [query, search] = useState('')
  const used = new Set(graph.nodes.filter(n => n.type === 'TASK').map(n => n.taskId))
  const rows = tasks.filter(t => matches(query, t.name, t.targetTable))
  return <section className="wf-palette">
    <div className="row"><h3>同步任务</h3><small>{used.size} / {MAX_NODES - 2} 已添加</small></div>
    <SearchBox value={query} set={search} placeholder="搜索任务或目标表" />
    <small className="wf-tip">点击添加或拖到画布</small>
    <div className="wf-tasks">
      {rows.map(t => {
        const picked = used.has(t.id)
        const disabled = picked || graph.nodes.length >= MAX_NODES
        return <button className="wf-task" key={t.id} disabled={disabled} title={t.name}
          onClick={() => add(t.id)} draggable={!disabled} onDragStart={e => {
            e.dataTransfer.effectAllowed = 'copy'
            e.dataTransfer.setData(TASK_DRAG, String(t.id))
          }}>
          <GripVertical size={14} /><span><strong>{t.name}</strong><small>→ {t.targetTable}</small></span>
          {picked ? <Check size={15} className="ok" /> : <Plus size={15} />}
        </button>
      })}
      {!rows.length && <p className="wf-no-tasks">{tasks.length ? '没有匹配的任务' : '先创建一个同步任务，再把它放到画布上。'}</p>}
    </div>
    <button className="link" onClick={() => show({ kind: 'tasks' })}><Plus size={15} />新建同步任务</button>
  </section>
}

function ExternalRules({ graph, warnings, update }: {
  graph: Graph, warnings: DependencyWarning[], update: (graph: Graph) => void
}) {
  const { tasks } = useWorkspace()
  const options = warnings.filter(w => w.kind === 'EXTERNAL')
  const nodes = graph.nodes.filter(n => n.external || options.some(w => w.other.id === n.taskId))
  if (!nodes.length) return null
  return <section className="wf-external">
    <h3>外部上游就绪检查</h3>
    <small>每个节点可选一个上游，检查同步是否成功、读写非空且通过强规则。手动和定时运行可等待 0 至 60 分钟，0 表示不等待。补数据和续跑直接按未就绪策略处理。</small>
    {nodes.map(n => {
      const rule = n.external
      const name = tasks.find(t => t.id === n.taskId)?.name || '任务 #' + n.taskId
      const choices = options.filter(w => w.other.id === n.taskId).map(w => w.writer)
      const change = (external?: External) => update({ ...graph, nodes: graph.nodes.map(item =>
        item.id === n.id ? { ...item, external } : item) })
      return <div className="wf-rule" key={n.id}>
        <strong title={name}>{name}</strong>
        <select aria-label={name + '的外部上游'} value={rule?.taskId ?? ''} onChange={e => {
          const taskId = Number(e.target.value)
          change(taskId ? { policy: 'SAME_DAY', block: false, ...rule, taskId } : undefined)
        }}>
          <option value="">仅提示，不检查</option>
          {rule && !choices.some(t => t.id === rule.taskId) && <option value={rule.taskId}>上游 #{rule.taskId} 已失效，请重选</option>}
          {choices.map(t => <option key={t.id} value={t.id}>{t.name} → {t.targetTable}</option>)}
        </select>
        {rule && <>
          <select aria-label={name + '的检查范围'} value={rule.policy} onChange={e => change(e.target.value === 'SAME_DAY'
            ? { ...rule, policy: 'SAME_DAY', hours: undefined } : { ...rule, policy: 'RECENT', hours: 24 })}>
            <option value="SAME_DAY">同业务日</option>
            <option value="RECENT">最近 N 小时（不含补数据）</option>
          </select>
          {rule.policy === 'RECENT' && <input aria-label={name + '的检查小时数'} type="number" min={1} max={720}
            value={rule.hours ?? ''} onChange={e => change({ ...rule, hours: e.target.value ? Number(e.target.value) : undefined })} />}
          <label className="wf-wait">最多等待
            <input aria-label={name + '的等待分钟数'} type="number" min={0} max={60} step={1} placeholder="0"
              value={rule.waitMinutes ?? ''} onChange={e => change({ ...rule, waitMinutes: e.target.value ? Number(e.target.value) : undefined })} />
            分钟
          </label>
          <select aria-label={name + '的未就绪处理'} value={rule.block ? 'BLOCK' : 'WARN'}
            onChange={e => change({ ...rule, block: e.target.value === 'BLOCK' })}>
            <option value="WARN">告警并继续</option>
            <option value="BLOCK">阻断此分支</option>
          </select>
        </>}
      </div>
    })}
  </section>
}

function WorkflowEditor({ flow, back, saved }: { flow?: Workflow, back: () => void, saved: () => void }) {
  const { projectId, tasks, sources, notify, show, setWorkflowDirty } = useWorkspace()
  const [name, setName] = useState(flow?.name ?? '')
  const [description, setDescription] = useState(flow?.description ?? '')
  const [cron, setCron] = useState(flow?.cron ?? '')
  const [enabled, enable] = useState(flow?.enabled ?? false)
  // 撤销历史达到上限后首项会被丢弃，单独保留原始画布供退出时比较。
  const [initial] = useState<Graph>(() => flow ? {
    nodes: flow.nodes.map(({ id, type, taskId, x, y, external }) => ({ id, type, taskId, x, y, external })),
    edges: flow.edges,
  } : blankGraph())
  const [stack, setStack] = useState([initial])
  const [index, setIndex] = useState(0)
  const graph = stack[index] ?? initial
  const [focus, setFocus] = useState('')
  const selectedTask = graph.nodes.find(node => node.id === focus)?.taskId
  const selected = tasks.find(task => task.id === selectedTask)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const dirty = graph !== initial || name !== (flow?.name ?? '') || description !== (flow?.description ?? '') ||
    cron !== (flow?.cron ?? '') || enabled !== (flow?.enabled ?? false)
  const issue = graphIssue(graph)
  const warnings = dependencyWarnings(graph, tasks, taskSources, sources)
  const warningCount = issue ? 0 : warnings.length
  useEffect(() => {
    if (!dirty) return
    setWorkflowDirty(true)
    function warn(e: BeforeUnloadEvent) {
      e.preventDefault()
      e.returnValue = true
    }
    window.addEventListener('beforeunload', warn)
    return () => {
      window.removeEventListener('beforeunload', warn)
      setWorkflowDirty(false)
    }
  }, [dirty, setWorkflowDirty])

  function leave() {
    if (!dirty) return back()
    show({ kind: 'confirm', title: '放弃未保存的修改？', label: '放弃修改', danger: true,
      message: '返回列表后，当前画布和配置的修改将丢失。',
      action: async () => { show(null); back() },
    })
  }
  function update(next: Graph) {
    if (busy || next === graph) return
    const versions = [...stack.slice(0, index + 1), next].slice(-HISTORY_LIMIT)
    setStack(versions)
    setIndex(versions.length - 1)
    setFocus('')
    setError('')
  }
  function add(taskId: number, pos?: { x: number, y: number }) {
    if (!tasks.some(t => t.id === taskId)) return
    const next = addTask(graph, taskId, pos)
    if (next === graph) return notify('任务已添加或节点数达到上限', true)
    update(next)
    if (!pos) setFocus(next.nodes.at(-1)?.id ?? '')
  }
  function save() {
    setError('')
    if (!name.trim()) return setError('请填写工作流名称')
    if (issue) return setError(issue)
    if (cron.trim() && cron.trim().split(/\s+/).length !== 6) return setError('Cron 请按秒、分、时、日、月、星期填写六段')
    if (!warningCount) return persist()
    show({ kind: 'confirm', title: '保存工作流', label: '继续保存', workflow: graph,
      message: '「' + name.trim() + '」存在需要确认的任务依赖。',
      action: async () => {
        show(null)
        await persist()
      },
    })
  }
  async function persist() {
    setBusy(true)
    try {
      await request<Workflow>(flow ? '/workflows/' + flow.id : '/workflows', flow ? 'PUT' : 'POST', {
        projectId, name: name.trim(), description: description.trim(), cron: cron.trim(), enabled: !!cron.trim() && enabled,
        configVersion: flow?.configVersion, nodes: graph.nodes, edges: graph.edges,
      })
      notify('工作流已保存')
      saved()
    } catch (err) {
      setError(reason(err))
    } finally {
      setBusy(false)
    }
  }
  return <fieldset className="wf-editor" disabled={busy} inert={busy} aria-busy={busy}>
    <div className="page-title">
      <div className="wf-title"><button className="icon" aria-label="返回工作流列表" onClick={leave}><ArrowLeft size={19} /></button>
        <h1>{flow ? '编辑工作流' : '新建工作流'}</h1>
        {flow && <VersionButton flow={flow} baseline={flow.configVersion} />}</div>
      <button className="primary" onClick={save}>{busy ? <LoaderCircle className="spin" size={15} /> : <Save size={15} />}保存工作流</button>
    </div>
    <section className="card wf-info">
      <Field title="工作流名称" required><input maxLength={80} placeholder="输入工作流名称" value={name} onChange={e => setName(e.target.value)} /></Field>
      <Field title="说明"><input maxLength={500} value={description} placeholder="选填" onChange={e => setDescription(e.target.value)} /></Field>
      <CronFields cron={cron} setCron={setCron} enabled={enabled} enable={enable} />
    </section>
    <ErrorBox message={error} />
    <section className="card wf-board">
      <TaskPalette graph={graph} add={add} />
      <div className="wf-workbench">
        <div className="wf-tools">
          <h3>编排画布</h3>
          <small>{graph.nodes.length} 个节点 · {graph.edges.length} 条连线</small>
          <span className="spacer" />
          <button className="icon" disabled={index === 0} onClick={() => { setIndex(i => i - 1); setFocus(''); setError('') }}
            title="撤销" aria-label="撤销"><Undo2 size={16} /></button>
          <button className="icon" disabled={index === stack.length - 1} onClick={() => { setIndex(i => i + 1); setFocus(''); setError('') }}
            title="重做" aria-label="重做"><Redo2 size={16} /></button>
          <button disabled={graph.nodes.length < 3} title="按任务添加顺序重新串联，覆盖当前连线，可撤销" onClick={() => update(sequence(graph))}>
            <ArrowRight size={15} />顺序串联</button>
          <button disabled={graph.nodes.length < 3} onClick={() => update(arrange(graph))}><LayoutGrid size={14} />自动布局</button>
        </div>
        <WorkflowCanvas graph={graph} change={update} dropTask={add} selected={focus} inspect={node => setFocus(node.id)} />
        {selected && <div className="wf-runtime wf-definition">
          <strong>{selected.name} · V{selected.configVersion}</strong>
          <span>{taskSources(selected).join('、')} → {selected.targetTable}</span>
          <span>{selected.mappingMode === 'SQL' ? 'SQL 映射' : '字段映射'} ·
            {selected.syncMode === 'FULL' ? ' 全量' : selected.syncMode === 'TIME' ? ' 时间增量' : ' 数字增量'} ·
            {selected.writeMode === 'insert' ? ' 追加写入' : ' 插入或更新'}</span>
          <span>超时 {selected.timeoutSeconds} 秒 · {selected.retryCount ? '最多重试 ' + selected.retryCount + ' 次' : '不自动重试'}</span>
          {selected.enabled && <span>独立调度已启用 · {selected.cron}</span>}
          <button className="link" onClick={() => show({ kind: 'tasks', item: selected })}>查看任务配置</button>
        </div>}
        <div className="wf-help">
          {issue ? <><GitBranch size={15} />{issue}</> : <><Check size={15} className="ok" />画布连接有效</>}
          {warningCount > 0 && <span className="wf-count">依赖检查有 {warningCount} 项提示，保存时请确认</span>}
          <span className="spacer" /><small>分支独立执行，汇合节点等待全部上游成功。</small>
        </div>
        <ExternalRules graph={graph} warnings={warnings} update={update} />
      </div>
    </section>
  </fieldset>
}

function NodeLog({ node, live }: { node: FlowNode, live: boolean }) {
  const { show } = useWorkspace()
  const log = useQuery<Run>(node.runId ? '/runs/' + node.runId : '', 0, live ? 3000 : undefined)
  const run = log.data
  // 弱规则检测可能晚于工作流结束，此时只刷新仍在检测的节点。
  useEffect(() => {
    if (live || !run?.qualityPending || log.busy) return
    const timer = window.setTimeout(log.reload, 3000)
    return () => window.clearTimeout(timer)
  }, [live, run?.qualityPending, log.busy, log.reload])
  const started = run?.startTime && Date.parse(run.startTime + '+08:00')
  const ended = run?.endTime ? Date.parse(run.endTime + '+08:00') : Date.now()
  return <div className="wf-log">
    <ErrorBox message={log.error} retry={log.reload} />
    {log.loading ? <Loading /> : log.data ? <>
      <div className="wf-metrics"><strong>同步实例 #{log.data.id}</strong>
        <span>读取 {count(log.data.readCount)}</span><span>估算写入 {estimatedWrites(log.data)}</span><span>错误 {count(log.data.errorCount)}</span>
        {qualityLabel(log.data) && <span>{qualityLabel(log.data)}</span>}
        <button className="link" onClick={() => show({ kind: 'log', id: log.data!.id })}>查看实例</button>
      </div>
      <div className="wf-metrics">
        <span>开始 {date(log.data.startTime)}</span><span>结束 {date(log.data.endTime)}</span>
        {started && ended >= started && <span>耗时 {duration((ended - started) / 1000)}</span>}
      </div>
      <RunInfo run={log.data} />
      {log.data.status === 'UNKNOWN' && <button className="link danger"
        onClick={() => show({ kind: 'log', id: log.data!.id })}>核对执行结果</button>}
      {log.data.message && <p>{log.data.message}</p>}
      <pre>{log.data.log || '暂无运行日志'}</pre>
    </> : !node.runId && <p>{node.message || '此节点尚无同步实例。'}</p>}
  </div>
}

function Instance({ run, reload, resumed, blocked, archived }: {
  run: WorkflowRun, reload: () => void, resumed: (id: number) => void, blocked: boolean, archived: boolean
}) {
  const { tasks, show, notify } = useWorkspace()
  const [id, setId] = useState('')
  const names = new Map(tasks.map(t => [t.id, t.name]))
  const nodes = run.nodes.filter(n => n.type === 'TASK')
  const selected = run.nodes.find(n => n.id === id) || nodes.find(n => n.status === 'UNKNOWN') ||
    nodes.find(n => n.status === 'FAILED') ||
    nodes.find(n => n.status === 'RETRY_WAIT') || nodes.find(n => n.externalDeadline) ||
    nodes.find(n => n.status === 'RUNNING') || nodes[0]
  const success = nodes.filter(n => n.status === 'SUCCEEDED').length
  const recheck = nodes.filter(n => n.qualityBlocked && n.status === 'FAILED').length
  const resumeLabel = recheck ? '重新校验并继续' : '从失败节点续跑'
  function resume() {
    const pending = nodes.filter(n => n.status !== 'SUCCEEDED' && !n.qualityBlocked)
    const append = pending.some(n => tasks.find(t => t.id === n.taskId)?.writeMode === 'insert')
    show({ kind: 'confirm', title: resumeLabel, label: recheck ? '确认复检' : '确认续跑', workflow: run,
      message: (recheck ? '按原范围复检 ' + recheck + ' 个已写入节点，不重复同步或推进位点。全部通过后，' : '') +
        '保留 ' + success + ' 个成功节点。' +
        (pending.length ? '按当前配置执行其余 ' + pending.length + ' 个失败或未运行的节点。' : '') +
        '沿用原业务日期，生成独立实例。' +
        (run.backfillId ? '仅处理该业务日，原补数据批次保持不变。' : '') +
        (append ? '包含追加写入，若上次已部分写入，请先核对目标数据。' : ''),
      action: async () => {
        const next = await request<WorkflowRun>('/workflow-runs/' + run.id + (recheck ? '/recheck' : '/resume'), 'POST')
        show(null)
        resumed(next.id)
        notify((recheck ? '复检通过，' : '') + '已开始续跑，实例 #' + next.id)
      },
    })
  }
  function cancel() {
    show({ kind: 'confirm', title: '取消工作流运行', label: '确认取消', danger: true,
      message: '取消实例 #' + run.id + ' 将停止正在运行的分支，未执行的任务将跳过。已写入的数据不会回滚。',
      action: async () => {
        await request<WorkflowRun>('/workflow-runs/' + run.id + '/cancellation', 'PUT')
        show(null)
        reload()
        notify('已提交取消请求')
      },
    })
  }
  return <>
    <div className="wf-tools">
      <h3>实例 #{run.id}</h3><FlowStatus status={run.status} />
      <small>{run.resumeOfId ? (run.triggerType === 'RECHECK' ? '复检续跑自 #' : '续跑自 #') + run.resumeOfId : run.triggerType === 'BACKFILL' ? '补数据 #' + run.backfillId : run.triggerType === 'CRON' ? '定时' : '手动'}
        {' · '}{success} / {nodes.length} 个任务成功</small>
      <span className="spacer" />
      {!archived && run.status === 'FAILED' && <button className="primary" disabled={blocked} onClick={resume}>
        <Play size={14} />{resumeLabel}</button>}
      {!archived && active(run) && (!run.backfillId || run.resumeOfId) && <button className="danger" disabled={run.status === 'CANCELLING'} onClick={cancel}><CircleStop size={15} />取消运行</button>}
    </div>
    <div className="wf-runtime">
      {run.configVersion ? <VersionButton snapshot={run.configVersion}
        flow={{ id: run.workflowId, projectId: run.projectId, name: run.workflowName }} /> : <span>运行配置未记录</span>}
      {run.plannedTime && <span>计划执行 {date(run.plannedTime)}</span>}
      <span>开始 {date(run.startTime)}</span><span>结束 {date(run.endTime)}</span>
      {run.businessDate && <span>业务日期 {run.businessDate}</span>}
      {run.message && <span>{run.message}</span>}
    </div>
    <WorkflowCanvas graph={run} selected={selected?.id} inspect={n => setId(n.id)} />
    <div className="wf-monitor">
      <div className="wf-select-node">
        <h3>节点详情</h3>
        <select aria-label="选择运行节点" value={selected?.id ?? ''} onChange={e => setId(e.target.value)}>
          {run.nodes.map(n => <option key={n.id} value={n.id}>{nodeTitle(n, names)}</option>)}
        </select>
        {selected?.status && <FlowStatus status={selected.status} />}
        {selected?.external && <small>外部上游 #{selected.external.taskId} · {externalText(selected.external,
          run.triggerType === 'MANUAL' || run.triggerType === 'CRON')}</small>}
        {selected?.externalDeadline && <small>{waitUntil(selected.externalDeadline)}</small>}
        {selected && run.edges.filter(edge => edge.target === selected.id).map(edge => {
          const parent = run.nodes.find(node => node.id === edge.source)
          return parent && <button className="link" key={edge.source} onClick={() => setId(parent.id)}>
            上游 · {nodeTitle(parent, names)} {parent.status && <FlowStatus status={parent.status} />}
          </button>
        })}
        {selected?.runId && selected?.message && <small>{selected.message}</small>}
      </div>
      {selected && <NodeLog node={selected} live={active(run)} />}
    </div>
  </>
}

function FlowHistory({ screen, version, back }: { screen: Extract<Screen, { page: 'history' }>, version: number, back: () => void }) {
  const { projectId } = useWorkspace()
  const [id, choose] = useState(screen.runId)
  const [linked, setLinked] = useState(screen.runId)
  const [day, setDay] = useState('')
  const records = useHistory<HistoryPage<WorkflowRun> & { active: boolean, resumed: number[] }>(
    '/workflow-runs/page', { projectId, workflowId: screen.id, selectedId: linked, date: day }, version, 6000, 10)
  function inspect(value: number) {
    setLinked(value)
    choose(value)
    setDay('')
    records.go(1)
  }
  const selected = id || records.data?.rows[0]?.id
  // 历史列表已含完整快照。终态直接使用列表数据，避免迟到的详情响应覆盖终态。
  const snapshot = records.data?.rows.find(item => item.id === selected)
  const needsDetail = selected && (!snapshot || active(snapshot))
  const detail = useQuery<WorkflowRun>(needsDetail ? '/workflow-runs/' + selected : '', version, 2500)
  const cancelling = snapshot?.status === 'CANCELLING' && detail.data?.status === 'RUNNING'
  const run = cancelling ? snapshot : detail.data ?? snapshot
  const finishedId = detail.data && !active(detail.data) ? detail.data.id : undefined
  const reload = records.reload
  useEffect(() => {
    if (finishedId) reload()
  }, [finishedId, reload])
  return <>
    <div className="page-title"><div className="wf-title">
      <button className="icon" aria-label="返回工作流列表" onClick={back}><ArrowLeft size={19} /></button>
      <h1>{screen.name} · 运行历史</h1></div>
      {screen.flow ? <BackfillButton flow={screen.flow} locked={records.data?.active} inspect={inspect} />
        : <span className="badge">工作流已归档 · 只读</span>}</div>
    <ErrorBox message={records.error} retry={records.reload} />
    <section className="card wf-board wf-history">
      <div className="wf-palette">
        <div className="row"><h3>运行实例</h3><small>共 {records.data?.total ?? 0} 条</small></div>
        <HistoryDate label="业务日期" value={day} set={value => { choose(undefined); setDay(value) }} />
        <HistoryPager data={records.data} go={page => { choose(undefined); records.go(page) }} compact />
        <div className="wf-tasks" key={day + '-' + records.data?.page}>
          {records.loading && <Loading />}
          {records.data?.rows.map(item => <button key={item.id} className={'wf-record' + (item.id === selected ? ' chosen' : '')}
            onClick={() => choose(item.id)}>
            <span className="row">#{item.id} <FlowStatus status={item.id === selected && run ? run.status : item.status} /></span>
            <small>{item.resumeOfId ? '续跑自 #' + item.resumeOfId : item.backfillId && item.businessDate ? '补数 · ' + item.businessDate : date(item.startTime)}</small>
          </button>)}
        </div>
      </div>
      <div className="wf-workbench">
        <ErrorBox message={detail.error} retry={detail.reload} />
        {!run && (detail.loading || records.loading) ? <Loading /> : run ?
          <Instance key={run.id} run={run} reload={() => { detail.reload(); records.reload() }}
            archived={!screen.flow}
            blocked={!records.data || records.data.active || records.data.resumed.includes(run.id)}
            resumed={next => { inspect(next); records.reload() }} /> :
          !detail.error && <Empty>暂无运行记录</Empty>}
      </div>
    </section>
  </>
}

export function Workflows({ version, initialRunId, onDetail }: {
  version: number, initialRunId?: number, onDetail: (title: string) => void
}) {
  const { projectId, show, notify, navigate } = useWorkspace()
  const [jump, setJump] = useState(initialRunId)
  const linked = useQuery<WorkflowRun>(jump ? '/workflow-runs/' + jump : '')
  const [screen, open] = useState<Screen>({ page: 'list' })
  useEffect(() => {
    const title = screen.page === 'edit' ? (screen.flow ? '编辑工作流' : '新建工作流')
      : screen.page === 'history' ? '运行历史' : ''
    onDetail(title)
    if (title) window.scrollTo(0, 0)
  }, [screen, onDetail])
  const [checking, check] = useState<Workflow>()
  const [query, search] = useState('')
  const flows = useQuery<Workflow[]>('/workflows?projectId=' + projectId, version, screen.page === 'list' ? 20000 : undefined)
  const recent = useQuery<WorkflowRunSummary[]>(
    screen.page === 'list' ? '/workflow-runs/latest?projectId=' + projectId : '', version, 6000,
  )
  const latest = new Map(recent.data?.map(item => [item.workflowId, item]))
  const list = (flows.data || []).filter(f => matches(query, f.name, f.description))
  useEffect(() => {
    if (!jump || !flows.data || (!linked.data && !linked.error)) return
    const flow = flows.data.find(f => f.id === linked.data?.workflowId)
    if (linked.data?.projectId === projectId) {
      open({ page: 'history', id: linked.data.workflowId, name: flow?.name ?? linked.data.workflowName, runId: jump, flow })
    } else notify(linked.error || '对应工作流不属于当前工作空间', true)
    setJump(undefined)
  }, [jump, flows.data, linked.data, linked.error, projectId, notify])
  const back = () => initialRunId ? navigate('workflows') : open({ page: 'list' })
  const history = (flow: Workflow, runId?: number) => open({ page: 'history', id: flow.id, name: flow.name, runId, flow })
  function start(flow: Workflow) {
    show({ kind: 'confirm', title: '启动工作流', label: '立即运行', workflow: flow,
      message: '「' + flow.name + '」将按连线依赖执行 ' + (flow.nodes.length - 2) + ' 个同步任务，并向各自的目标表写入数据。',
      action: async () => {
        const instance = await request<WorkflowRun>('/workflows/' + flow.id + '/runs', 'POST')
        show(null)
        history(flow, instance.id)
      },
    })
  }
  function remove(flow: Workflow) {
    show({ kind: 'confirm', title: '删除工作流', label: '确认删除', danger: true,
      message: '确认删除「' + flow.name + '」？关联的同步任务将保留。',
      action: async () => {
        await request('/workflows/' + flow.id, 'DELETE')
        show(null)
        flows.reload()
        notify('工作流已删除')
      },
    })
  }
  if (screen.page === 'edit') return <WorkflowEditor flow={screen.flow} back={back} saved={() => {
    search('')
    back()
    flows.reload()
  }} />
  if (screen.page === 'history') return <FlowHistory screen={screen} back={back} version={version} />
  return <>
    <div className="page-title"><div><h1>工作流</h1><p>编排同步任务的执行顺序、并行分支和汇合依赖。</p></div>
      <Add click={() => open({ page: 'edit' })}>新建工作流</Add>
    </div>
    <ErrorBox message={flows.error} retry={flows.reload} />
    <ErrorBox message={recent.error} retry={recent.reload} />
    {checking && <WorkflowPreflight flow={checking} close={() => check(undefined)} />}
    <section className="card schedule-list schedule-flow-list">
      <div className="toolbar"><SearchBox value={query} set={search} placeholder="搜索工作流名称或说明" />
        <span className="total">{list.length} 个工作流</span></div>
      {flows.loading ? <Loading /> : !flows.data?.length ?
        <div className="wf-empty"><div aria-hidden="true"><Play size={16} /><ChevronRight size={15} />
          <ArrowRightLeft size={18} /><ChevronRight size={15} /><GitBranch size={17} /><ChevronRight size={15} />
          <CircleStop size={16} /></div>
          <h3>还没有工作流</h3><p>新建工作流后，拖入同步任务并连线，设置运行计划。</p>
        </div> :
        <Grid headers={['工作流名称', '同步任务', '调度计划', '最近运行', '操作']}
          empty={!list.length && <Empty>没有匹配的工作流</Empty>}>
          {list.map(flow => {
            const last = latest.get(flow.id)
            const locked = recent.loading || active(last)
            return <tr key={flow.id}>
              <td><button className="link name" disabled={locked} onClick={() => open({ page: 'edit', flow })}><FlowIcon size={16} />{flow.name}</button>
                {flow.description && <small className="sub clip" title={flow.description}>{flow.description}</small>}</td>
              <td>{flow.nodes.length - 2} 个</td>
              <td>{flow.cron ? <><code>{flow.cron}</code>
                <small className="sub">{flow.enabled ? '下次 ' + date(flow.nextRunTime) : '已暂停'}</small>
              </> : <span className="muted"><Clock size={13} /> 手动</span>}</td>
              <td>{last ? <button className="link" onClick={() => history(flow)}><FlowStatus status={last.status} /></button> : '—'}
                {last && <small className="sub">{date(last.startTime)}</small>}</td>
              <td><div className="actions">
                <button className="link" disabled={locked} onClick={() => start(flow)}><Play size={13} />启动</button>
                <button className="link" onClick={() => check(flow)}>运行前检查</button>
                <button className="link" disabled={locked} onClick={() => open({ page: 'edit', flow })}>编辑</button>
                <BackfillButton flow={flow} locked={locked} inspect={runId => history(flow, runId)} />
                <button className="link" onClick={() => history(flow)}><History size={14} />运行历史</button>
                <VersionButton flow={flow} locked={locked} onRestored={flows.reload} />
                <button className="icon danger" aria-label={'删除' + flow.name} title="删除" disabled={locked} onClick={() => remove(flow)}><Trash2 size={15} /></button>
              </div></td>
            </tr>
          })}
        </Grid>}
    </section>
  </>
}
