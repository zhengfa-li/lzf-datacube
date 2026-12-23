import { useCallback, useEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import {
  House, ArrowRightLeft, Boxes, CheckCircle2, ChevronDown, ChevronRight, CircleAlert,
  Database, FileSpreadsheet, FolderKanban, History, Layers3, LayoutDashboard, Menu, Plus,
  Activity, LogOut, Network, RefreshCw, Workflow, X, type LucideIcon,
} from 'lucide-react'
import { logout, reason, useQuery, type Asset, type Health, type Layer, type Project, type RunSummary, type Source, type Task } from './api'
import { Context, labels, useWorkspace, type Page, type Panel, type ProjectTarget, type Workspace } from './workspace'
import { Assets, CatalogEditor, Layers, Projects, Schema, Sources } from './catalog'
import { BatchEditor } from './batch'
import { SchemaCheck } from './batchSchema'
import { Job, RunLog, Runs, TaskEditor, Tasks } from './tasks'
import { Add, Confirm, ErrorBox, Loading, Modal } from './ui'
import './style.css'
import { Mark } from './Brand'
import { SessionGate } from './Login'
import { Home } from './Home'
import { Overview, Welcome } from './Overview'
import { MissedBackfill } from './Schedule'
import { Workflows } from './workflows'
import { Operations } from './Operations'
import { Lineage } from './Lineage'

const nav: Array<{ title: string, items: [Page, LucideIcon][] }> = [
  { title: '工作空间', items: [['overview', LayoutDashboard], ['projects', FolderKanban]] },
  { title: '数据管理', items: [['sources', Database], ['layers', Layers3], ['assets', FileSpreadsheet], ['lineage', Network]] },
  { title: '数据集成', items: [['tasks', ArrowRightLeft], ['workflows', Workflow]] },
  { title: '运维管理', items: [['operations', Activity], ['runs', History]] },
]
const addLabel = {
  projects: '新建项目', sources: '新建数据源', assets: '登记表', layers: '新建分层', tasks: '新建任务',
}

function Content({ page, filter, version }: { page: Exclude<Page, 'home'>, filter: number, version: number }) {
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
    case 'missed': return <MissedBackfill {...panel} />
    case 'log': return <RunLog key={panel.id} id={panel.id} />
    case 'job': return <Job task={panel.task} />
    case 'confirm': return <Confirm panel={panel} />
    default: return <CatalogEditor panel={panel} />
  }
}

const storageKey = 'datax.web.project'
function App({ username }: { username: string }) {
  const [signingOut, setSigningOut] = useState(false)
  const [hash, setHash] = useState(location.hash)
  const [collapsed, collapse] = useState(false)
  const [panel, show] = useState<Panel | null>(null)
  const [toast, setToast] = useState<{ message: string, error?: boolean }>()
  const [selection, select] = useState(() => Number(localStorage.getItem(storageKey)))
  const [version, bump] = useState(0)
  const workflowDirty = useRef(false)
  const setWorkflowDirty = useCallback((dirty: boolean) => { workflowDirty.current = dirty }, [])
  const canLeaveWorkflow = useCallback((reset = true) => {
    if (!workflowDirty.current) return true
    if (!window.confirm('工作流尚未保存，离开将丢失本次修改。确定离开？')) return false
    if (reset) workflowDirty.current = false
    return true
  }, [])
  const [segment = '', param] = hash.slice(1).split('/')
  const page = Object.hasOwn(labels, segment) ? segment as Page : 'home'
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
  const projects = useQuery<Project[]>('/projects', version, page === 'home' ? 30000 : undefined)
  const project = projects.data?.find(p => p.id === selection) || projects.data?.[0]
  const projectId = project?.id || 0
  // 首页按项目聚合，只有查看实例或补跑时才需要载入所属项目的配置。
  const needsProject = page !== 'home' || (panel && panel.kind !== 'projects')
  const query = (resource: string) => needsProject && projectId ? '/' + resource + '?projectId=' + projectId : ''
  const health = useQuery<Health>(page === 'home' ? '' : '/health', version, 20000)
  const sources = useQuery<Source[]>(query('sources'), version)
  const layers = useQuery<Layer[]>(page === 'home' ? '' : query('layers'), version)
  const assets = useQuery<Asset[]>(page === 'home' ? '' : query('assets'), version)
  const tasks = useQuery<Task[]>(query('tasks'), version, page === 'tasks' ? 7500 : undefined)
  const latest = useQuery<RunSummary[]>(page === 'tasks' || page === 'overview' ? query('runs/latest') : '', version, 4500)
  const list = [projects, sources, layers, assets, tasks, latest]
  const errors = list.find(q => q.error)?.error
  function navigate(page: Page, filter?: number) {
    location.hash = page + (filter ? '/' + filter : '')
    collapse(false)
  }
  function selectProject(id: number, target?: ProjectTarget) {
    if (!canLeaveWorkflow()) return
    if (target && !projects.data?.some(p => p.id === id)) {
      setToast({ message: '未找到记录所属项目，请刷新后重试。', error: true })
      projects.reload()
      return
    }
    localStorage.setItem(storageKey, String(id))
    select(id)
    if (!target) navigate('overview')
    else if (target.kind === 'workflow-run') navigate('workflows', target.id)
    else show(target)
  }
  async function signOut() {
    if (signingOut || !canLeaveWorkflow(false)) return
    setSigningOut(true)
    try {
      await logout()
    } catch (error) {
      setToast({ message: reason(error), error: true })
      setSigningOut(false)
    }
  }
  const refresh = useCallback(() => bump(n => n + 1), [])
  const value: Workspace = {
    project, projectId, projects: projects.data || [], sources: sources.data || [], assets: assets.data || [],
    layers: [...(layers.data || [])].sort((a, b) => a.sortOrder - b.sortOrder), tasks: tasks.data || [],
    latestRuns: latest.data ?? [], latestRunsReady: !!latest.data && !latest.error,
    health: health.data, notify: (message, error) => setToast({ message, error }),
    refresh, show, navigate, selectProject, setWorkflowDirty,
  }
  const ready = health.data?.ready && !health.error
  const tip = health.error || health.data?.message || '正在检查服务状态'
  return <Context.Provider value={value}>
    <header className="top">
      <button className="mobile-toggle" aria-label="切换菜单" onClick={() => collapse(!collapsed)}><Menu size={20} /></button>
      <button className="brand" onClick={() => navigate('home')}><Mark />DataX</button>
      <span className="brand-label">数据集成工作台</span>
      <span className="spacer" />
      {page !== 'home' && <button className={'health' + (ready ? ' online' : '')} title={tip} onClick={() => {
        health.reload()
        setToast({ message: tip, error: !ready })
      }}><span />{health.loading ? '状态检查中' : ready ? '执行服务正常' : '执行服务未就绪'}</button>}
      <button className="logout" title={'退出登录 · ' + username} aria-label="退出登录" disabled={signingOut} onClick={signOut}>
        <span>{username}</span><LogOut size={16} />退出</button>
    </header>
    {collapsed && <button className="scrim" aria-label="收起菜单" onClick={() => collapse(false)} />}
    <aside className={collapsed ? 'open' : ''}>
      <nav>
        <button onClick={() => navigate('home')} aria-current={page === 'home' ? 'page' : undefined}>
          <House size={17} />首页</button>
        <div className="project-switch"><Boxes size={18} />
          <select aria-label="切换项目" disabled={!project} value={projectId} onChange={e => selectProject(Number(e.target.value))}>
            {!project && <option value="0">暂无项目</option>}
            {projects.data?.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
          </select><ChevronDown size={14} /></div>
        {nav.map(group => <div className="group" key={group.title}>
          <small>{group.title}</small>
          {group.items.map(([id, Icon]) => <button key={id} onClick={() => navigate(id)}
            aria-current={page === id ? 'page' : undefined} disabled={!project && id !== 'projects' && id !== 'overview'}>
            <Icon size={17} />{labels[id]}</button>)}
        </div>)}
      </nav>
      <button className="create-project" onClick={() => { collapse(false); show({ kind: 'projects' }) }}><Plus size={16} />新建项目</button>
    </aside>
    <main>
      <div className="crumb"><span>数据集成</span><ChevronRight size={13} /><strong>{labels[page]}</strong>
        <span className="spacer" /><button className="icon" onClick={refresh} title="刷新" aria-label="刷新">
          <RefreshCw size={16} className={projects.busy ? 'spin' : ''} /></button>
      </div>
      <div className="content">
        <ErrorBox message={errors} retry={refresh} />
        {projects.loading ? <Loading /> : !projects.data ? null : page === 'home' ? <Home version={version} /> :
          page !== 'projects' && list.some(q => q.loading) ? <Loading /> : !project ? <Welcome /> :
            <Content page={page} filter={filter} version={version} key={hash + ':' + projectId} />}
      </div>
    </main>
    {panel && (panel.kind === 'missed' && (tasks.loading || tasks.error)
      ? <Modal title="补跑漏调日期">{tasks.loading ? <Loading /> : <ErrorBox message={tasks.error} retry={tasks.reload} />}</Modal>
      : <Editor panel={panel} key={panel.kind} />)}
    {toast && <div role="status" className={'toast' + (toast.error ? ' problem' : '')}>
      {toast.error ? <CircleAlert size={17} /> : <CheckCircle2 size={17} />}{toast.message}
      <button className="icon" aria-label="关闭通知" onClick={() => setToast(undefined)}><X size={14} /></button>
    </div>}
  </Context.Provider>
}

createRoot(document.getElementById('root')!).render(<SessionGate>{username => <App username={username} />}</SessionGate>)
