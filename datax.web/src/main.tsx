import { useCallback, useEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { ArrowLeft, CheckCircle2, CircleAlert, LogOut, Menu, RefreshCw, X } from 'lucide-react'
import { logout, reason, useQuery, type Asset, type Health, type Layer, type Project, type RunSummary, type Source, type Task } from './api'
import { Context, labels, useWorkspace, type Page, type Panel, type ProjectTarget, type Workspace } from './workspace'
import { Assets, CatalogEditor, Layers, Projects, Schema, Sources } from './catalog'
import { BatchEditor } from './batch'
import { SchemaCheck } from './batchSchema'
import { Job, RunLog, Runs, TaskEditor, Tasks } from './tasks'
import { Add, Confirm, ErrorBox, Loading, Modal } from './ui'
import './style.css'
import { Breadcrumb, isGlobalPage, Navigation, WorkspaceSwitcher } from './Navigation'
import { Mark } from './Brand'
import { SessionGate } from './Login'
import { Home } from './Home'
import { Overview, Welcome } from './Overview'
import { MissedBackfill } from './Schedule'
import { Workflows } from './workflows'
import { Operations } from './Operations'
import { Lineage } from './Lineage'

const addLabel = {
  projects: '新建工作空间', sources: '新建数据源', assets: '登记表', layers: '新建分层', tasks: '新建任务',
}

function Content({ page, filter, version, onDetail }: {
  page: Exclude<Page, 'home'>, filter: number, version: number, onDetail: (title: string) => void
}) {
  const { project, sources, layers, show, navigate } = useWorkspace()
  const [selectedLayer, setSelectedLayer] = useState(filter)
  const layerId = layers.some(layer => layer.id === selectedLayer) ? selectedLayer : 0
  if (page === 'workflows') return <Workflows version={version} initialRunId={filter} onDetail={onDetail} />
  if (page === 'operations') return <Operations version={version} />
  if (page === 'lineage') return <Lineage assetId={filter} />
  const create = page === 'overview' ? sources.length ? 'tasks' : 'sources' : page
  return <>
    <div className="page-title"><div>
      {page === 'overview' ? <div className="overview-title">
        <button className="icon" title="返回工作空间列表" aria-label="返回工作空间列表"
          onClick={() => navigate('projects')}><ArrowLeft size={19} /></button>
        <h1>{project?.name}</h1>
      </div> : <h1>{labels[page]}</h1>}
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
  const [{ hash, visit }, setRoute] = useState(() => ({ hash: location.hash, visit: 0 }))
  const [detail, setDetail] = useState('')
  const [menuOpen, setMenuOpen] = useState(false)
  const menuToggle = useRef<HTMLButtonElement>(null)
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
  // 编辑器、运行历史和列表可能共用一个地址。显式导航时重置页面局部状态，普通刷新保留。
  const enterPage = useCallback((nextHash: string) => {
    setRoute(previous => ({ hash: nextHash, visit: previous.visit + 1 }))
    setDetail('')
    show(null)
    setMenuOpen(false)
    window.scrollTo(0, 0)
  }, [])
  useEffect(() => {
    function changePage() {
      if (!canLeaveWorkflow()) {
        history.replaceState(history.state, '', location.pathname + location.search + hash)
        return
      }
      enterPage(location.hash)
    }
    window.addEventListener('hashchange', changePage)
    return () => window.removeEventListener('hashchange', changePage)
  }, [canLeaveWorkflow, enterPage, hash])
  useEffect(() => {
    if (!menuOpen) return
    function dismiss(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        setMenuOpen(false)
        menuToggle.current?.focus()
      }
    }
    window.addEventListener('keydown', dismiss)
    return () => window.removeEventListener('keydown', dismiss)
  }, [menuOpen])
  useEffect(() => {
    if (!toast) return
    const timer = window.setTimeout(() => setToast(undefined), toast.error ? 6500 : 3200)
    return () => window.clearTimeout(timer)
  }, [toast])
  const projects = useQuery<Project[]>('/projects', version, page === 'home' ? 30000 : undefined)
  const project = projects.data?.find(p => p.id === selection) || projects.data?.[0]
  const projectId = project?.id || 0
  // 全局页面不依赖当前工作空间的资源，只有从首页打开实例或补跑时才加载相关配置。
  const needsProject = !isGlobalPage(page) || panel?.kind === 'log' || panel?.kind === 'missed'
  const query = (resource: string) => needsProject && projectId ? '/' + resource + '?projectId=' + projectId : ''
  const health = useQuery<Health>(page === 'home' ? '' : '/health', version, 20000)
  const sources = useQuery<Source[]>(query('sources'), version)
  const layers = useQuery<Layer[]>(isGlobalPage(page) ? '' : query('layers'), version)
  const assets = useQuery<Asset[]>(isGlobalPage(page) ? '' : query('assets'), version)
  const tasks = useQuery<Task[]>(query('tasks'), version, page === 'tasks' ? 7500 : undefined)
  const latest = useQuery<RunSummary[]>(page === 'tasks' || page === 'overview' ? query('runs/latest') : '', version, 4500)
  const list = [projects, sources, layers, assets, tasks, latest]
  const errors = list.find(q => q.error)?.error
  function openPage(destination: Page, id?: number) {
    const nextHash = '#' + destination + (id ? '/' + id : '')
    if (location.hash !== nextHash) history.pushState(null, '', nextHash)
    enterPage(nextHash)
  }
  function navigate(destination: Page, id?: number) {
    if (canLeaveWorkflow()) openPage(destination, id)
  }
  function selectProject(id: number, target?: ProjectTarget) {
    if (target && !projects.data?.some(p => p.id === id)) {
      setToast({ message: '未找到对应的工作空间，请刷新后重试。', error: true })
      projects.reload()
      return
    }
    if (!canLeaveWorkflow()) return
    localStorage.setItem(storageKey, String(id))
    select(id)
    if (!target) openPage('overview')
    else if (target.kind === 'switch') openPage(isGlobalPage(page) ? 'overview' : page)
    else if (target.kind === 'workflow-run') openPage('workflows', target.id)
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
      <button ref={menuToggle} className="mobile-toggle" aria-label="切换菜单" aria-controls="workspace-sidebar"
        aria-expanded={menuOpen} onClick={() => setMenuOpen(!menuOpen)}>{menuOpen ? <X size={20} /> : <Menu size={20} />}</button>
      <button className="brand" title="返回运行总览" onClick={() => navigate('home')}><Mark />DataX</button>
      <span className="brand-label">数据集成工作台</span>
      <WorkspaceSwitcher loading={projects.loading} />
      <span className="spacer" />
      {page !== 'home' && <button className={'health' + (ready ? ' online' : '')} title={tip} onClick={() => {
        health.reload()
        setToast({ message: tip, error: !ready })
      }}><span />{health.loading ? '状态检查中' : ready ? '执行服务正常' : '执行服务未就绪'}</button>}
      <button className="logout" title={'退出登录 · ' + username} aria-label="退出登录" disabled={signingOut} onClick={signOut}>
        <span>{username}</span><LogOut size={16} />退出</button>
    </header>
    {menuOpen && <button className="scrim" aria-label="收起菜单" onClick={() => setMenuOpen(false)} />}
    <aside id="workspace-sidebar" className={menuOpen ? 'open' : ''}>
      <Navigation page={page} />
    </aside>
    <main>
      <div className="crumb"><Breadcrumb page={page} detail={detail} />
        <span className="spacer" /><button className="icon" onClick={refresh} title="刷新" aria-label="刷新">
          <RefreshCw size={16} className={projects.busy ? 'spin' : ''} /></button>
      </div>
      <div className="content">
        <ErrorBox message={errors} retry={refresh} />
        {projects.loading ? <Loading /> : !projects.data ? null : page === 'home' ? <Home key={visit} version={version} /> :
          page !== 'projects' && list.some(q => q.loading) ? <Loading /> : !project ? <Welcome /> :
            <Content page={page} filter={filter} version={version} onDetail={setDetail} key={visit + ':' + projectId} />}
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
