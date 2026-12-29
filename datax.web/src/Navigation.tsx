import { useEffect, useState } from 'react'
import {
  Activity, ArrowRightLeft, ChartNoAxesCombined, ChevronDown, ChevronRight,
  Database, FileSpreadsheet, FolderKanban, History, Layers3, Network, Workflow, type LucideIcon,
} from 'lucide-react'
import { labels, useWorkspace, type Page } from './workspace'

type Section = {
  id: string
  title: string
  items: [[Page, LucideIcon], ...[Page, LucideIcon][]]
}

const sections: Section[] = [
  { id: 'integration', title: '数据集成', items: [['sources', Database], ['tasks', ArrowRightLeft], ['workflows', Workflow]] },
  { id: 'operations', title: '任务运维', items: [['runs', History], ['operations', Activity]] },
  { id: 'assets', title: '数据资产', items: [['assets', FileSpreadsheet], ['lineage', Network], ['layers', Layers3]] },
]

export function isGlobalPage(page: Page) {
  return page === 'home' || page === 'projects'
}

function sectionFor(page: Page) {
  return sections.find(section => section.items.some(([id]) => id === page))
}

export function WorkspaceSwitcher({ loading }: { loading: boolean }) {
  const { projects, project, projectId, selectProject } = useWorkspace()
  return <label className="workspace-switch">
    <span>工作空间</span>
    <select aria-label="切换工作空间" title={project?.name} disabled={!project} value={projectId}
      onChange={e => selectProject(Number(e.target.value), { kind: 'switch' })}>
      {!project && <option value="0">{loading ? '加载中…' : '暂无工作空间'}</option>}
      {projects.map(p => <option key={p.id} value={p.id}>{p.name}</option>)}
    </select>
    <ChevronDown size={15} />
  </label>
}

export function Breadcrumb({ page, detail }: { page: Page, detail?: string }) {
  const { navigate } = useWorkspace()
  const section = sectionFor(page)
  const parent = page === 'overview' ? 'projects' : section?.items[0][0] ?? 'home'
  const group = page === 'overview' ? labels.projects : section?.title ?? '工作台'
  return <nav className="breadcrumb" aria-label="面包屑">
    <button onClick={() => navigate(parent)} title={'前往' + labels[parent]}>{group}</button>
    <ChevronRight size={13} />
    <button onClick={() => navigate(page)} aria-current={detail ? undefined : 'page'}
      title={page === 'overview' ? '返回工作空间概览' : '返回' + labels[page]}>{labels[page]}</button>
    {detail && <><ChevronRight size={13} /><strong aria-current="page">{detail}</strong></>}
  </nav>
}

function Entry({ id, icon: Icon, page }: { id: Page, icon: LucideIcon, page: Page }) {
  const { navigate } = useWorkspace()
  return <button className="nav-entry" onClick={() => navigate(id)} aria-current={page === id ? 'page' : undefined}>
    <Icon size={17} />{labels[id]}
  </button>
}

function MenuSection({ section, page }: { section: Section, page: Page }) {
  const active = sectionFor(page) === section
  const key = 'datax.web.nav.' + section.id
  const [folded, fold] = useState(() => !active && typeof window !== 'undefined' && localStorage.getItem(key) === 'closed')
  // 从概览、告警或历史链接跳转时，当前页面应在菜单中可见。
  useEffect(() => {
    if (active) fold(false)
  }, [page, active])
  function toggle() {
    if (folded) localStorage.removeItem(key)
    else localStorage.setItem(key, 'closed')
    fold(!folded)
  }
  return <div className="nav-section">
    <button className="nav-heading" aria-expanded={!folded} aria-controls={'nav-' + section.id}
      onClick={toggle} data-active={active && folded || undefined}>
      {section.title}<ChevronDown size={14} />
    </button>
    <div id={'nav-' + section.id} hidden={folded}>
      {section.items.map(([id, Icon]) => <Entry key={id} id={id} icon={Icon} page={page} />)}
    </div>
  </div>
}

export function Navigation({ page }: { page: Page }) {
  const { project } = useWorkspace()
  return <nav className="workspace-nav" aria-label="工作台导航">
    <Entry id="home" icon={ChartNoAxesCombined} page={page} />
    <Entry id="projects" icon={FolderKanban} page={page === 'overview' ? 'projects' : page} />
    {project && sections.map(section => <MenuSection key={section.id} section={section} page={page} />)}
  </nav>
}
