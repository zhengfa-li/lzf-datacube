import {
  ArrowRight, CheckCircle2, ChevronRight, Database, FileSpreadsheet, History, Layers3, Workflow, type LucideIcon,
} from 'lucide-react'
import { running } from './api'
import { Illustration } from './Brand'
import { Add } from './ui'
import { count, useWorkspace, type Page } from './workspace'

const intro: [LucideIcon, string, string, 'sources' | 'assets' | 'tasks'][] = [
  [Database, '连接数据源', '添加 MySQL 或 PostgreSQL 连接，测试连通性并查看表结构。', 'sources'],
  [Layers3, '整理数据目录', '登记物理表，按 ODS、DWD 等分层管理。', 'assets'],
  [Workflow, '配置同步任务', '选择字段映射或多表 SQL 查询，设置写入方式和调度。', 'tasks'],
]

export function Welcome() {
  const { show } = useWorkspace()
  return <div className="welcome">
    <section className="card hero">
      <div>
        <span className="kicker">DATAX &nbsp; / &nbsp; 数据集成</span>
        <h1>创建第一个工作空间</h1>
        <p>在同一工作空间中管理数据源、分层和同步任务。</p>
        <Add click={() => show({ kind: 'projects' })}>新建工作空间</Add>
      </div>
      <Illustration />
    </section>
    <h2 className="steps-title">工作空间创建后</h2>
    <div className="steps">{intro.map(([Icon, title, detail], i) => <section className="card step" key={title}>
      <div className="row"><span className={'tile tint-' + i}><Icon size={21} /></span>
        <span className="step-num">0{i + 1}</span></div>
      <h3>{title}</h3><p>{detail}</p>
    </section>)}</div>
  </div>
}

export function Overview() {
  const { sources, assets, tasks, layers, latestRuns, latestRunsReady, navigate, show } = useWorkspace()
  const resources = { sources, assets, tasks }
  const stats: [Page, LucideIcon, string, number][] = [
    ['sources', Database, '数据源', sources.length], ['assets', FileSpreadsheet, '已登记表', assets.length],
    ['tasks', Workflow, '同步任务', tasks.length], ['runs', History, '进行中的任务', latestRuns.filter(running).length],
  ]
  return <>
    <div className="stats">{stats.map(([page, Icon, label, value], i) =>
      <button className="card stat" key={page} onClick={() => navigate(page)}>
        <span className={'tile tint-' + i}><Icon size={21} /></span><span>{label}<b>{page === 'runs' && !latestRunsReady ? '—' : count(value)}</b></span>
        <ChevronRight className="stat-arrow" size={15} />
      </button>)}</div>
    <div className="overview-grid">
      <section className="card summary"><h3>快速开始</h3>
        {intro.map(([Icon, title, detail, kind]) => {
          const done = resources[kind].length > 0
          return <button className="quick" key={title} onClick={() =>
            done ? navigate(kind) : show({ kind })}>
            <Icon size={18} /><span><strong>{title}</strong><small className="sub">{detail}</small></span>
            {done ? <CheckCircle2 className="ok" size={17} /> : <ChevronRight size={15} />}
          </button>
        })}
      </section>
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
  </>
}
