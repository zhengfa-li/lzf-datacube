import { useCallback, useEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import {
  ArrowRight, ArrowRightLeft, Boxes, CheckCircle2, ChevronDown, ChevronRight, CircleAlert,
  Database, FileSpreadsheet, FolderKanban, History, Layers3, LayoutDashboard, Menu, Plus,
  Activity, Network, RefreshCw, Workflow, X, type LucideIcon,
} from 'lucide-react'
import { running, useQuery, type Asset, type Health, type Layer, type Project, type Run, type RunSummary, type Source, type Task } from './api'
import { Context, count, labels, useWorkspace, type Page, type Panel, type Workspace } from './workspace'
import { Assets, CatalogEditor, Layers, Projects, Schema, Sources } from './catalog'
import { BatchEditor } from './batch'
import { SchemaCheck } from './batchSchema'
import { Job, RunLog, Runs, RunTable, TaskEditor, Tasks } from './tasks'
import { Add, Confirm, ErrorBox, Loading } from './ui'
import './style.css'
import { Workflows } from './workflows'
import { Operations } from './Operations'
import { Lineage } from './Lineage'

const nav: Array<{ title: string, items: [Page, LucideIcon][] }> = [
  { title: '工作空间', items: [['overview', LayoutDashboard], ['projects', FolderKanban]] },
  { title: '数据管理', items: [['sources', Database], ['assets', FileSpreadsheet], ['layers', Layers3], ['lineage', Network]] },
  { title: '数据同步', items: [['tasks', ArrowRightLeft], ['workflows', Workflow]] },
  { title: '运维管理', items: [['operations', Activity], ['runs', History]] },
]
const addLabel = {
  projects: '新建项目', sources: '新建数据源', assets: '登记表', layers: '新建分层', tasks: '新建任务',
}
const intro: [LucideIcon, string, string, 'sources' | 'assets' | 'tasks'][] = [
  [Database, '连接数据源', '添加 MySQL 或 PostgreSQL 连接，测试连通性并查看表结构。', 'sources'],
  [Layers3, '整理数据目录', '登记物理表，按 ODS、DWD 等分层管理。', 'assets'],
  [Workflow, '配置同步任务', '选择字段映射或多表 SQL 查询，设置写入方式和调度。', 'tasks'],
]

function Mark() {
  return <svg viewBox="0 0 34 32" width="33" height="31" aria-hidden="true">
    <path fill="#5495ff" d="M1 6 12 0l11 6-11 6zM1 9l10 6v12L1 21z" />
    <path fill="#62e0ef" d="M33 11 23 5 12 11l11 6zM33 14l-9 5v12l9-5z" />
    <path fill="#fff" d="m13 14 9 5v12l-9-5z" />
  </svg>
}
function Illustration() {
  return <svg viewBox="0 0 420 260" className="illustration" aria-hidden="true">
    <defs>
      <linearGradient id="side" x1="0" x2="1">
        <stop stopColor="#6baeff" /><stop offset=".5" stopColor="#4980f1" /><stop offset=".5" stopColor="#225ce2" /><stop offset="1" stopColor="#5287ff" />
      </linearGradient>
      <linearGradient id="face" x1="0" x2=".65" y1="0" y2="1">
        <stop stopColor="#fff" /><stop offset="1" stopColor="#e2f1ff" />
      </linearGradient>
      <g id="plane">
        <path d="M-83 -1v19q0 5 7 9l69 39q7 4 14 0l69-39q7-4 7-9V-1z" fill="url(#side)" />
        <path d="M-76 -8 -7 -47Q0 -51 7 -47L76 -8Q90 0 76 8L7 47Q0 51-7 47L-76 8Q-90 0-76 -8Z"
          fill="url(#face)" stroke="#9ec4ff" strokeWidth="1.5" />
        <path d="m-67 18 13 7m5 3 2 1" fill="none" stroke="white" strokeWidth="3" strokeLinecap="round" />
      </g>
    </defs>
    <g stroke="#a3c7ff" fill="none" strokeWidth="1.4">
      <path d="m16 95 72-43 85 48m74 18 82-48 73 40M22 168l75 43 56-32m114 0 63 36 69-40" strokeDasharray="5 5" />
      <path d="m71 134 68 39m119-6 90-52" stroke="#5a91ee" strokeWidth="2" />
      <circle cx="88" cy="52" r="4.5" fill="#fff" /><circle cx="329" cy="70" r="4.5" fill="#fff" />
      <circle cx="97" cy="211" r="4.5" fill="#fff" /><circle cx="330" cy="215" r="4.5" fill="#fff" />
    </g>
    <use href="#plane" transform="translate(60 120) scale(.42)" />
    <use href="#plane" transform="translate(358 101) scale(.42)" />
    <use href="#plane" transform="translate(210 170)" />
    <use href="#plane" transform="translate(210 136)" />
    <use href="#plane" transform="translate(210 102)" />
    <g transform="translate(210 92) scale(1 .58) rotate(45)">
      <rect width="17" height="45" x="-33" y="0" rx="3" fill="#5bbdea" />
      <rect width="17" height="65" x="-8" y="-20" rx="3" fill="#477ffd" />
      <rect width="17" height="83" x="17" y="-38" rx="3" fill="#2256d9" />
    </g>
    <g fill="none" stroke="#3c78e7" strokeWidth="4" strokeLinecap="round">
      <path d="M60 130V83m-8 8 8-8 8 8M358 69v39m-8-8 8 8 8-8" />
    </g>
  </svg>
}

function Welcome() {
  const { show } = useWorkspace()
  return <div className="welcome">
    <section className="card hero">
      <div>
        <span className="kicker">DATAX &nbsp; / &nbsp; 数据集成</span>
        <h1>创建第一个集成项目</h1>
        <p>在同一项目中管理数据源、分层和同步任务。</p>
        <Add click={() => show({ kind: 'projects' })}>新建项目</Add>
      </div>
      <Illustration />
    </section>
    <h2 className="steps-title">项目创建后</h2>
    <div className="steps">{intro.map(([Icon, title, detail], i) => <section className="card step" key={title}>
      <div className="row"><span className={'tile tint-' + i}><Icon size={21} /></span>
        <span className="step-num">0{i + 1}</span></div>
      <h3>{title}</h3><p>{detail}</p>
    </section>)}</div>
  </div>
}

function Trends({ runs }: { runs: Run[] }) {
  const days = Array.from({ length: 7 }, (_, i) => {
    const day = new Date()
    day.setDate(day.getDate() - 6 + i)
    const stamp = [day.getFullYear(), String(day.getMonth() + 1).padStart(2, '0'), String(day.getDate()).padStart(2, '0')].join('-')
    const rows = runs.filter(r => (r.startTime || r.addedTime || '').startsWith(stamp))
    return {
      label: stamp.slice(5).replace('-', '/'),
      ok: rows.filter(r => r.status === 'SUCCEEDED').length,
      fail: rows.filter(r => r.status === 'FAILED').length,
    }
  })
  const max = Math.max(1, ...days.map(d => d.ok + d.fail))
  return <section className="card summary">
    <div className="row"><h3>近 7 天运行趋势</h3><div className="legend"><span>成功</span><span>失败</span></div></div>
    <div className="bars">{days.map(d => <div className="day" key={d.label} title={d.label + ' 成功 ' + d.ok + ' 次，失败 ' + d.fail + ' 次'}>
      <small>{d.ok + d.fail}</small>
      <i className="bar fail" style={{ height: 105 * d.fail / max }} /><i className="bar" style={{ height: 105 * d.ok / max }} />
      <small>{d.label}</small>
    </div>)}</div>
    <small className="sub">按最近 200 条运行记录统计</small>
  </section>
}

function Overview() {
  const { sources, assets, tasks, layers, runs, latestRuns, latestRunsReady, navigate, show } = useWorkspace()
  const resources = { sources, assets, tasks }
  const stats: [Page, LucideIcon, string, number][] = [
    ['sources', Database, '数据源', sources.length], ['assets', FileSpreadsheet, '已登记表', assets.length],
    ['tasks', Workflow, '同步任务', tasks.length], ['runs', History, '运行中 / 排队中', latestRuns.filter(running).length],
  ]
  return <>
    <div className="stats">{stats.map(([page, Icon, label, value], i) =>
      <button className="card stat" key={page} onClick={() => navigate(page)}>
        <span className={'tile tint-' + i}><Icon size={21} /></span><span>{label}<b>{page === 'runs' && !latestRunsReady ? '—' : count(value)}</b></span>
        <ChevronRight className="stat-arrow" size={15} />
      </button>)}</div>
    <div className="overview-grid">
      {runs.length ? <Trends runs={runs} /> :
        <section className="card summary"><h3>快速开始</h3>
          {intro.map(([Icon, title, detail, kind]) => {
            const done = resources[kind].length > 0
            return <button className="quick" key={title} onClick={() =>
              done ? navigate(kind) : show({ kind })}>
              <Icon size={18} /><span><strong>{title}</strong><small className="sub">{detail}</small></span>
              {done ? <CheckCircle2 className="ok" size={17} /> : <ChevronRight size={15} />}
            </button>
          })}
        </section>}
      <section className="card summary">
        <div className="row"><h3>分层表分布</h3>
          <button className="link" onClick={() => navigate('layers')}>管理分层 <ArrowRight size={14} /></button></div>
        <div className="layer-chart">
          {!layers.length && <p className="muted">暂无分层</p>}
          {layers.map(l => {
            const n = assets.filter(a => a.layerId === l.id).length
            return <button key={l.id} className="layer-bar" onClick={() => navigate('assets', l.id)}>
              <span title={l.code + ' · ' + l.name}>{l.code}</span>
              <span className="track"><i style={{ width: 100 * n / (assets.length || 1) + '%' }} /></span>
              <span>{n} 张</span></button>
          })}
        </div>
      </section>
    </div>
    <section className="card">
      <div className="toolbar"><h3>最近运行</h3><span className="spacer" />
        <button className="link" onClick={() => navigate('runs')}>全部记录 <ArrowRight size={14} /></button></div>
      <RunTable rows={runs.slice(0, 5)} compact />
    </section>
  </>
}

function Content({ page, filter, version }: { page: Page, filter: number, version: number }) {
  const { project, sources, layers, show } = useWorkspace()
  const [selectedLayer, setSelectedLayer] = useState(filter)
  const layerId = layers.some(layer => layer.id === selectedLayer) ? selectedLayer : 0
  if (page === 'workflows') return <Workflows version={version} initialRunId={filter} />
  if (page === 'operations') return <Operations version={version} />
  if (page === 'lineage') return <Lineage assetId={filter} />
  const create = page === 'overview' ? sources.length ? 'tasks' : 'sources' : page
  return <>
    <div className="page-title"><div><h1>{page === 'overview' ? project?.name : labels[page]}</h1>
      {page === 'overview' && project?.description && <p>{project.description}</p>}</div>
      {create !== 'runs' && <Add click={() => show(create === 'assets' ? { kind: 'assets', layerId } : { kind: create })}>{addLabel[create]}</Add>}
    </div>
    {page === 'overview' && <Overview />}
    {page === 'projects' && <Projects />}
    {page === 'sources' && <Sources />}
    {page === 'assets' && <Assets layerId={layerId} selectLayer={setSelectedLayer} />}
    {page === 'layers' && <Layers />}
    {page === 'tasks' && <Tasks />}
    {page === 'runs' && <Runs filter={filter} version={version} />}
  </>
}

function Editor({ panel }: { panel: Panel }) {
  switch (panel.kind) {
    case 'schema': return <Schema panel={panel} key={panel.source.id + ':' + panel.table} />
    case 'tasks': return <TaskEditor panel={panel} />
    case 'batch': return <BatchEditor initialSource={panel.sourceId} />
    case 'schema-check': return <SchemaCheck task={panel.task} />
    case 'log': return <RunLog key={panel.id} id={panel.id} />
    case 'job': return <Job task={panel.task} />
    case 'confirm': return <Confirm panel={panel} />
    default: return <CatalogEditor panel={panel} />
  }
}

const storageKey = 'datax.web.project'
function App() {
  const [hash, setHash] = useState(location.hash)
  const [collapsed, collapse] = useState(false)
  const [panel, show] = useState<Panel | null>(null)
  const [toast, setToast] = useState<{ message: string, error?: boolean }>()
  const [selection, select] = useState(() => Number(localStorage.getItem(storageKey)))
  const [version, bump] = useState(0)
  const workflowDirty = useRef(false)
  const setWorkflowDirty = useCallback((dirty: boolean) => { workflowDirty.current = dirty }, [])
  const canLeaveWorkflow = useCallback(() => {
    if (!workflowDirty.current) return true
    if (!window.confirm('工作流尚未保存，离开将丢失本次修改。确定离开？')) return false
    workflowDirty.current = false
    return true
  }, [])
  const [segment = '', param] = hash.slice(1).split('/')
  const page = Object.hasOwn(labels, segment) ? segment as Page : 'overview'
  const filter = Number(param) || 0
  useEffect(() => {
    function changePage() {
      if (!canLeaveWorkflow()) {
        history.replaceState(history.state, '', location.pathname + location.search + hash)
        return
      }
      setHash(location.hash)
      show(null)
      collapse(false)
    }
    window.addEventListener('hashchange', changePage)
    return () => window.removeEventListener('hashchange', changePage)
  }, [canLeaveWorkflow, hash])
  useEffect(() => {
    if (!toast) return
    const timer = window.setTimeout(() => setToast(undefined), toast.error ? 6500 : 3200)
    return () => window.clearTimeout(timer)
  }, [toast])
  const projects = useQuery<Project[]>('/projects', version)
  const project = projects.data?.find(p => p.id === selection) || projects.data?.[0]
  const projectId = project?.id || 0
  const query = (resource: string) => projectId ? '/' + resource + '?projectId=' + projectId : ''
  const health = useQuery<Health>('/health', version, 20000)
  const sources = useQuery<Source[]>(query('sources'), version)
  const layers = useQuery<Layer[]>(query('layers'), version)
  const assets = useQuery<Asset[]>(query('assets'), version)
  const tasks = useQuery<Task[]>(query('tasks'), version, page === 'tasks' ? 7500 : undefined)
  const runs = useQuery<Run[]>(page === 'overview' ? query('runs') : '', version, 4500)
  const latest = useQuery<RunSummary[]>(page === 'tasks' || page === 'overview' ? query('runs/latest') : '', version, 4500)
  const list = [projects, sources, layers, assets, tasks, runs, latest]
  const errors = list.find(q => q.error)?.error
  function navigate(page: Page, filter?: number) {
    location.hash = page + (filter ? '/' + filter : '')
    collapse(false)
  }
  function selectProject(id: number) {
    if (!canLeaveWorkflow()) return
    localStorage.setItem(storageKey, String(id))
    select(id)
    navigate('overview')
  }
  const refresh = useCallback(() => bump(n => n + 1), [])
  const value: Workspace = {
    project, projectId, projects: projects.data || [], sources: sources.data || [], assets: assets.data || [],
    layers: [...(layers.data || [])].sort((a, b) => a.sortOrder - b.sortOrder), tasks: tasks.data || [],
    runs: runs.data || [], latestRuns: latest.data ?? [], latestRunsReady: !!latest.data && !latest.error,
    health: health.data, notify: (message, error) => setToast({ message, error }),
    refresh, show, navigate, selectProject, setWorkflowDirty,
  }
  const ready = health.data?.ready && !health.error
  const tip = health.error || health.data?.message || '正在检查服务状态'
  return <Context.Provider value={value}>
    <header className="top">
      <button className="mobile-toggle" aria-label="切换菜单" onClick={() => collapse(!collapsed)}><Menu size={20} /></button>
      <button className="brand" onClick={() => navigate('overview')}><Mark />DataX</button>
      <span className="brand-label">数据集成工作台</span>
      <span className="spacer" />
      <button className={'health' + (ready ? ' online' : '')} title={tip} onClick={() => {
        health.reload()
        setToast({ message: tip, error: !ready })
      }}><span />{health.loading ? '状态检查中' : ready ? '执行服务正常' : '执行服务未就绪'}</button>
    </header>
    {collapsed && <button className="scrim" aria-label="收起菜单" onClick={() => collapse(false)} />}
    <aside className={collapsed ? 'open' : ''}>
      <div className="project-switch"><Boxes size={18} />
        <select aria-label="切换项目" disabled={!project} value={projectId} onChange={e => selectProject(Number(e.target.value))}>
          {!project && <option value="0">暂无项目</option>}
          {projects.data?.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
        </select><ChevronDown size={14} /></div>
      <nav>{nav.map(group => <div className="group" key={group.title}>
        <small>{group.title}</small>
        {group.items.map(([id, Icon]) => <button key={id} onClick={() => navigate(id)}
          aria-current={page === id ? 'page' : undefined} disabled={!project && id !== 'projects' && id !== 'overview'}>
          <Icon size={17} />{labels[id]}</button>)}
      </div>)}</nav>
      <button className="create-project" onClick={() => { collapse(false); show({ kind: 'projects' }) }}><Plus size={16} />新建项目</button>
    </aside>
    <main>
      <div className="crumb"><span>数据集成</span><ChevronRight size={13} /><strong>{labels[page]}</strong>
        <span className="spacer" /><button className="icon" onClick={refresh} title="刷新" aria-label="刷新">
          <RefreshCw size={16} className={projects.busy ? 'spin' : ''} /></button>
      </div>
      <div className="content">
        <ErrorBox message={errors} retry={refresh} />
        {projects.loading || (page !== 'projects' && list.some(q => q.loading)) ? <Loading /> :
          !projects.data ? null : !project ? <Welcome /> :
            <Content page={page} filter={filter} version={version} key={hash + ':' + projectId} />}
      </div>
    </main>
    {panel && <Editor panel={panel} key={panel.kind} />}
    {toast && <div role="status" className={'toast' + (toast.error ? ' problem' : '')}>
      {toast.error ? <CircleAlert size={17} /> : <CheckCircle2 size={17} />}{toast.message}
      <button className="icon" aria-label="关闭通知" onClick={() => setToast(undefined)}><X size={14} /></button>
    </div>}
  </Context.Provider>
}

createRoot(document.getElementById('root')!).render(<App />)
