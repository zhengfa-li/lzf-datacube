import { useId, useMemo, useState } from 'react'
import { ArrowLeft, ArrowRight, ArrowRightLeft, Database, FileSpreadsheet, GitBranch, History, Network } from 'lucide-react'
import { taskSources, type Task } from './api'
import { Empty, Grid, SearchBox } from './ui'
import { findName, matches, useWorkspace } from './workspace'
import { buildLineage, pathOf, trace, type Direction, type Relation, type TableNode } from './lineageGraph'
import './lineage.css'

type SelectTable = (table: TableNode) => void
const nodeName = (table: TableNode) => table.asset?.name || table.tableName
const relationTitle = (t: TableNode) => nodeName(t) + ' · ' + t.tableName

function TableCard({ table, choose, links }: { table: TableNode, choose: SelectTable, links?: Task[] }) {
  const { sources, layers } = useWorkspace()
  const layer = layers.find(l => l.id === table.asset?.layerId)
  const source = findName(sources, table.sourceId)
  const tooltip = links ? '切换到 ' + source + '.' + table.tableName + ' · 关联任务 ' + links.map(t => t.name).join('、') : '查看表详情'
  return <button className={'ln-table' + (links ? '' : ' current')} title={tooltip} onClick={() => choose(table)}>
    <span className="ln-topline">
      <span className="badge blue">{layer?.code || '未分层'}</span>
      <span>{source}</span>
    </span>
    <strong>{nodeName(table)}</strong>
    <small>{table.asset ? table.tableName : links?.length === 1 ? links[0]?.name : source + '.' + table.tableName}</small>
    {links ? <span className="ln-foot"><ArrowRightLeft size={12} />{links.length} 个任务{links.some(t => t.mappingMode === 'SQL') && ' · SQL'}</span> :
      <span className="ln-foot"><FileSpreadsheet size={13} />查看表详情</span>}
  </button>
}

// 相邻表间画一条连线，多个任务、SQL 联表在影响清单中分别保留。
function Wires({ count, height, input }: { count: number, height: number, input?: boolean }) {
  const id = useId()
  const color = input ? '#56a79c' : '#598be8'
  return <svg className="ln-wires" aria-hidden="true" viewBox={'0 0 100 ' + height} preserveAspectRatio="none">
    <defs><marker id={id} markerHeight="9" markerWidth="10" orient="auto" refX="9" refY="4.5" markerUnits="userSpaceOnUse">
      <path d="M0 0 L10 4.5 L0 9 Z" fill={color} />
    </marker></defs>
    {Array.from({ length: count }, (_, i) => {
      const other = (i + .5) * height / count
      const y1 = input ? other : height / 2
      const y2 = input ? height / 2 : other
      return <path key={i} d={'M0 ' + y1 + ' C45 ' + y1 + ' 55 ' + y2 + ' 98 ' + y2}
        stroke={color} strokeWidth={1.65} fill="none" vectorEffect="non-scaling-stroke" markerEnd={'url(#' + id + ')'} />
    })}
  </svg>
}

function Diagram({ root, up, down, focus }: { root: TableNode, up: Relation[], down: Relation[], focus: SelectTable }) {
  const { sources, show } = useWorkspace()
  const [all, expand] = useState(false)
  const limit = all ? Infinity : 3
  const incoming = up.filter(r => r.depth === 1).slice(0, limit)
  const outgoing = down.filter(r => r.depth === 1).slice(0, limit)
  const crowded = root.upstream.size > 3 || root.downstream.size > 3
  const height = Math.max(174, 125 * incoming.length, 125 * outgoing.length)
  const detail = () => {
    const source = sources.find(s => s.id === root.sourceId)
    if (source) show({ kind: 'schema', source, table: root.tableName })
  }
  function side(rows: Relation[], input: boolean) {
    return <div className="ln-nodes">
      {rows.map(r => <TableCard key={r.table.key} table={r.table} choose={focus} links={r.via} />)}
      {!rows.length && <small>暂无{input ? '上游' : '下游'}表</small>}
    </div>
  }
  return <section className="card">
    <div className="toolbar ln-heading"><h3>直接血缘</h3><small>点击两侧表切换中心，点击中心查看表结构。</small>
      {crowded && <button className="link" onClick={() => expand(!all)}>{all ? '每侧显示前 3 张' : '展开全部相邻表'}</button>}
    </div>
    <div className="ln-viewport">
      <div className="ln-graph">
        <div className="ln-headings">
          <span>上游来源 · {root.upstream.size}</span><span>当前表</span><span>下游影响 · {root.downstream.size}</span>
        </div>
        <div className="ln-dag" style={{ height }}>
          {side(incoming, true)}
          <Wires count={incoming.length} height={height} input />
          <div className="ln-nodes"><TableCard table={root} choose={detail} /></div>
          <Wires count={outgoing.length} height={height} />
          {side(outgoing, false)}
        </div>
      </div>
    </div>
  </section>
}

function Impact({ direction, result, focus }: {
  direction: Direction, result: ReturnType<typeof trace>, focus: SelectTable
}) {
  const { sources, layers, show, navigate } = useWorkspace()
  const [tab, chooseTab] = useState<'tables' | 'tasks'>('tables')
  const [query, search] = useState('')
  const [scope, chooseScope] = useState('')
  const direct = result.tables.filter(r => r.depth === 1).length
  const tables = result.tables.filter(({ table, depth }) =>
    (!scope || (scope === 'direct' ? depth === 1 : depth > 1))
    && matches(query, table.tableName, table.asset?.name, findName(sources, table.sourceId)))
  const tasks = result.tasks.filter(t => matches(query, t.name, ...taskSources(t), t.targetTable))
  const prefix = direction === 'upstream' ? '上游' : '下游'
  function taskLink(t: Task) {
    return <button key={t.id} className="link" title="查看同步配置" onClick={() => show({ kind: 'job', task: t })}>{t.name}</button>
  }
  return <>
    <div className="toolbar">
      <div className="op-switch">
        <button aria-pressed={tab === 'tables'} onClick={() => { chooseTab('tables'); search('') }}>{prefix}表 {result.tables.length}</button>
        <button aria-pressed={tab === 'tasks'} onClick={() => { chooseTab('tasks'); search('') }}>关联任务 {result.tasks.length}</button>
      </div>
      <SearchBox value={query} set={search} placeholder={tab === 'tables' ? '搜索表名、资产或数据源' : '搜索任务名称或表名'} />
      {tab === 'tables' && <select value={scope} aria-label="按依赖层级筛选" onChange={e => chooseScope(e.target.value)}>
        <option value="">全部层级</option><option value="direct">直接关联</option><option value="indirect">间接关联</option>
      </select>}
      <span className="total">直接 {direct} 张 · 间接 {result.tables.length - direct} 张</span>
    </div>
    {result.cycle && <div className="ln-cycle"><GitBranch size={15} />检测到回到当前表的路径，已按物理表和任务去重。</div>}
    {tab === 'tables' ? <Grid headers={[prefix + '表', '层级', '分层', '最短路径示例', '操作']}
      empty={!tables.length && <Empty>没有符合条件的{prefix}表</Empty>}>
      {tables.map(relation => {
        const { table, depth } = relation
        const source = sources.find(s => s.id === table.sourceId)
        const layer = layers.find(l => l.id === table.asset?.layerId)
        return <tr key={table.key}>
          <td><button className="link name" onClick={() => focus(table)}>{nodeName(table)}</button>
            <small className="sub">{source?.name} · {table.tableName}</small></td>
          <td><span className={depth === 1 ? 'badge blue' : 'badge'}>{depth === 1 ? '直接' : '间接 · ' + depth + ' 级'}</span></td>
          <td>{layer?.code || '未分层'}</td>
          <td><div className="ln-path">{pathOf(relation, direction).map((node, i) =>
            <span key={node.key}>{i > 0 && <ArrowRight size={13} />}<span
              title={findName(sources, node.sourceId) + ' · ' + node.tableName}>{nodeName(node)}</span></span>)}</div></td>
          <td><div className="actions"><button className="link" onClick={() => focus(table)}>展开血缘</button>
            {source && <button className="link" onClick={() => show({ kind: 'schema', source, table: table.tableName })}>表详情</button>}</div></td>
        </tr>
      })}
    </Grid> :
      <Grid headers={['任务名称', '来源表', '目标表', '映射方式', '操作']}
        empty={!tasks.length && <Empty>没有符合条件的任务</Empty>}>
        {tasks.map(t => <tr key={t.id}>
          <td>{taskLink(t)}</td>
          <td><span className="ln-name">{findName(sources, t.sourceId)} · {taskSources(t).join('、')}</span></td>
          <td>{findName(sources, t.targetId)} · {t.targetTable}</td><td>{t.mappingMode === 'SQL' ? 'SQL' : '字段'}</td>
          <td><button className="link" onClick={() => navigate('runs', t.id)}><History size={15} />运行记录</button></td>
        </tr>)}
      </Grid>}
  </>
}

function Detail({ graph, root, focus }: { graph: ReturnType<typeof buildLineage>, root: TableNode, focus: SelectTable }) {
  const [direction, setDirection] = useState<Direction>('downstream')
  const up = useMemo(() => trace(graph, root, 'upstream'), [graph, root])
  const down = useMemo(() => trace(graph, root, 'downstream'), [graph, root])
  return <>
    <Diagram root={root} up={up.tables} down={down.tables} focus={focus} />
    <section className="card ln-impact">
      <div className="tabs">
        <button className={direction === 'downstream' ? 'active' : ''} onClick={() => setDirection('downstream')}>
          <Network size={15} />影响分析 · 下游 {down.tables.length}</button>
        <button className={direction === 'upstream' ? 'active' : ''} onClick={() => setDirection('upstream')}>
          <Database size={15} />来源追溯 · 上游 {up.tables.length}</button>
      </div>
      <Impact key={direction} direction={direction} result={direction === 'downstream' ? down : up} focus={focus} />
    </section>
  </>
}

export function Lineage({ assetId }: { assetId: number }) {
  const { assets, tasks, sources, navigate } = useWorkspace()
  const graph = useMemo(() => buildLineage(assets, tasks, taskSources, sources), [assets, tasks, sources])
  const ordered = useMemo(() => [...graph.values()].sort((a, b) =>
    (b.upstream.size + b.downstream.size) - (a.upstream.size + a.downstream.size)
    || a.tableName.localeCompare(b.tableName)), [graph])
  const [key, choose] = useState(() => ordered.find(t => t.assetIds.has(assetId))?.key || '')
  const [query, search] = useState('')
  const [source, setSource] = useState(0)
  const [history, setHistory] = useState<string[]>([])
  const byId = useMemo(() => new Map(assets.map(a => [a.id, a])), [assets])
  // 合并血缘节点后，查看结构仍使用用户选中的数据源账号。
  const options = ordered.filter(t => !source || t.sourceIds.has(source)).map(t => {
    const preferred = t.assetIds.has(assetId) ? byId.get(assetId) : undefined
    const sourceId = source || preferred?.sourceId || t.sourceId
    if (sourceId === t.sourceId) return t
    const asset = [...t.assetIds].map(id => byId.get(id)).find(a => a?.sourceId === sourceId)
    return { ...t, sourceId, asset }
  }).filter(t => matches(query, t.asset?.name, t.tableName, findName(sources, t.sourceId)))
  const current = options.find(t => t.key === key) || options[0]
  function jump(key: string) {
    search('')
    setSource(0)
    choose(key)
  }
  function focus(node: TableNode) {
    if (current && node !== current) setHistory(items => [...items.slice(-31), current.key])
    jump(node.key)
  }
  return <div className="ln-root">
    <div className="page-title"><div><h1>表级血缘</h1>
      <p>依据当前工作空间的字段映射和 SQL 来源表追溯依赖，包含未登记的任务表。</p></div></div>
    {!ordered.length ? <section className="card">
      <Empty action={<button className="primary" onClick={() => navigate('tasks')}>前往同步任务</button>}>登记数据表或配置同步任务后即可查看血缘。</Empty>
    </section> : <>
      <section className="card toolbar ln-controls">
        <select aria-label="按数据源筛选表" value={source} onChange={e => setSource(Number(e.target.value))}>
          <option value={0}>全部数据源</option>{sources.map(s => <option key={s.id} value={s.id}>{s.name}</option>)}
        </select>
        <SearchBox value={query} set={search} placeholder="搜索表名或资产名称" />
        <select className="ln-root-picker" aria-label="选择中心表" value={current?.key || ''} disabled={!options.length} onChange={e => choose(e.target.value)}>
          {!options.length && <option value="">无匹配表</option>}
          {options.map(t => <option key={t.key} value={t.key}>{findName(sources, t.sourceId)} · {t.asset ? relationTitle(t) : t.tableName}</option>)}
        </select>
        <span className="total">{options.length} 张表</span>
        {history.length > 0 && <button onClick={() => { jump(history.at(-1)!); setHistory(history.slice(0, -1)) }}><ArrowLeft size={14} />上一张表</button>}
      </section>
      {current ? <Detail key={current.key} graph={graph} root={current} focus={focus} /> :
        <section className="card"><Empty action={<button onClick={() => jump('')}>重置筛选</button>}>未找到匹配的数据表</Empty></section>}
    </>}
  </div>
}
