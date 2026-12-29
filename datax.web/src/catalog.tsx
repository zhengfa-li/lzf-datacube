import { useState } from 'react'
import { ArrowRight, Boxes, Database, FileSpreadsheet, KeyRound, LoaderCircle, Pencil, Waypoints } from 'lucide-react'
import { matches, useWorkspace, findName, date, type Panel } from './workspace'
import { databaseLabel, dbLabel, reason, request, tablePath, tables, taskSources, useQuery, type Asset, type Column, type Source, type Task } from './api'
import { Add, Delete, Empty, ErrorBox, Field, Grid, Loading, Modal, SearchBox, SourceSelect, TableSelect, useSave } from './ui'
import { BatchButton } from './batch'
import { tableIdentity } from './lineageGraph'
import { confirmationKey, sourceEndpoint, watermarkChoices, type CursorChoices, type SourceImpact } from './sourceImpact'
import { CursorFields } from './WatermarkChoice'

type CatalogPanel = Extract<Panel, { kind: 'projects' | 'sources' | 'layers' | 'assets' }>

export function CatalogEditor({ panel }: { panel: CatalogPanel }) {
  const { layers, sources, projectId, show, notify, refresh } = useWorkspace()
  const item = panel.item
  const source = panel.kind === 'sources' ? panel.item : undefined
  const asset = panel.kind === 'assets' ? panel.item : undefined
  const layer = panel.kind === 'layers' ? panel.item : undefined
  const [name, setName] = useState(item?.name ?? (panel.kind === 'assets' ? panel.tableName ?? '' : ''))
  const [description, setDescription] = useState(item?.description ?? '')
  const [host, setHost] = useState(source?.host ?? 'localhost')
  const [dbType, setDbType] = useState<Source['dbType']>(source?.dbType ?? 'MYSQL')
  const [schemaName, setSchemaName] = useState(source?.schemaName || 'public')
  const postgres = dbType === 'POSTGRESQL'
  const [port, setPort] = useState(source?.port ?? 3306)
  const [databaseName, setDatabase] = useState(source?.databaseName ?? '')
  const [username, setUsername] = useState(source?.username ?? '')
  const [password, setPassword] = useState('')
  const [code, setCode] = useState(layer?.code ?? '')
  const [sortOrder, setOrder] = useState(layer?.sortOrder ?? Math.min(99999, (layers.at(-1)?.sortOrder ?? 0) + 10))
  const [layerId, setLayerId] = useState(asset?.layerId ?? (panel.kind === 'assets' && panel.layerId || 0))
  const [sourceId, setSourceId] = useState(asset?.sourceId ?? (panel.kind === 'assets' && panel.sourceId || 0))
  const [tableName, setTableName] = useState(asset?.tableName ?? (panel.kind === 'assets' && panel.tableName || ''))
  const list = useQuery<string[]>(tables(sourceId))
  const address = { dbType, host: host.trim(), port, databaseName: databaseName.trim(), schemaName: postgres ? schemaName.trim() : '' }
  const endpoint = sourceEndpoint(address)
  const moving = source && endpoint !== sourceEndpoint(source)
  const impact = useQuery<SourceImpact>(moving ? '/sources/' + source.id + '/impact?projectId=' + projectId : '')
  const [confirmed, confirm] = useState('')
  const [choices, choose] = useState<CursorChoices>({})
  function clearReview() {
    confirm('')
    choose({})
  }
  const key = confirmationKey(impact.data, endpoint)
  const decisions = watermarkChoices(impact.data?.incrementalTasks ?? [], choices)
  const blocked = moving && (!impact.data || !!impact.error || impact.busy || impact.data.busy
    || !decisions || (!!key && confirmed !== key))
  const save = useSave(panel.kind, item)
  const names = { projects: '工作空间', sources: '数据源', layers: '分层', assets: '数据表' }
  const label = names[panel.kind]

  async function submit() {
    if (!name.trim()) throw new Error('请填写名称')
    const base = { name: name.trim(), description: description.trim() }
    switch (panel.kind) {
      case 'sources': {
        if (postgres && databaseName.trim().length > 63) throw new Error('PostgreSQL 库名最长 63 个字符')
        const values = { ...base, ...address, username: username.trim(), password }
        if (!moving) return save(values)
        if (blocked || !impact.data) throw new Error('请核对数据源变更影响')
        await request('/sources/' + source.id + '?impactToken=' + encodeURIComponent(impact.data.token),
          'PUT', { projectId, ...values, watermarkChoices: decisions })
        show(null)
        notify('修改已保存')
        refresh()
        return
      }
      case 'layers':
        return save({ ...base, code: code.trim(), sortOrder })
      case 'assets':
        return save({ ...base, sourceId, tableName, layerId })
      default:
        return save(base)
    }
  }

  return <Modal title={(item ? '编辑' : panel.kind === 'assets' ? '登记' : '新建') + label} submit={submit}
    disabled={blocked || (panel.kind === 'assets' && (!layerId || !list.data?.includes(tableName)))}>
    <div className="form-grid">
      {panel.kind === 'projects' && !item && <p className="note full">新建工作空间时，系统会自动创建 ODS、DWD、DIM、DWS、ADS 五个分层，可在「数据分层」中调整。</p>}
      {panel.kind === 'sources' && <Field title="数据库类型" required hint={source ? '如需更换类型，请新建数据源。' : undefined}>
        <select value={dbType} disabled={!!source} onChange={e => {
          const type = e.target.value as Source['dbType']
          setDbType(type)
          setPort(type === 'POSTGRESQL' ? 5432 : 3306)
        }}>
          <option value="MYSQL">MySQL</option>
          <option value="POSTGRESQL">PostgreSQL</option>
        </select>
      </Field>}
      {panel.kind === 'assets' && <>
        {(!sources.length || !layers.length) && <p className="note full">请先创建数据源和分层。</p>}
        <Field title="数据源" required><SourceSelect value={sourceId} set={id => {
          setSourceId(id)
          setName(previous => previous === tableName ? '' : previous)
          setTableName('')
        }} /></Field>
        <Field title="物理表" required><TableSelect tables={list.data} value={tableName} loading={list.loading} disabled={!sourceId}
          set={name => {
            setTableName(name)
            setName(n => n === tableName || !n ? name : n)
          }} /></Field>
        {list.error && <div className="full"><ErrorBox message={list.error} retry={list.reload} /></div>}
        <Field title="所属分层" required><select required value={layerId || ''} onChange={e => setLayerId(Number(e.target.value))}>
          <option disabled value="">请选择分层</option>
          {layers.map(l => <option value={l.id} key={l.id}>{l.code} · {l.name}</option>)}</select></Field>
      </>}
      <Field title={panel.kind === 'assets' ? '显示名称' : label + '名称'} required wide={panel.kind === 'projects'}>
        <input required maxLength={80} value={name} onChange={e => setName(e.target.value)} placeholder={'填写' + label + '名称'} /></Field>
      {panel.kind === 'sources' && <>
        <p className="note full">{postgres ? 'PostgreSQL 可作为同步来源和目标。每个连接对应一个数据库模式。' : 'MySQL 可用于数据目录、同步来源和目标。'}</p>
        <Field title="主机地址" required><input required maxLength={253} value={host} onChange={e => { clearReview(); setHost(e.target.value) }} /></Field>
        <Field title="端口" required><input required type="number" min="1" max="65535" value={port || ''} onChange={e => { clearReview(); setPort(Number(e.target.value)) }} /></Field>
        <Field title="数据库" wide={!postgres} required><input required maxLength={postgres ? 63 : 64} value={databaseName} onChange={e => { clearReview(); setDatabase(e.target.value) }} /></Field>
        {postgres && <Field title="模式（Schema）" required><input required maxLength={63} value={schemaName} onChange={e => { clearReview(); setSchemaName(e.target.value) }} /></Field>}
        <Field title="用户名" required><input required autoComplete="off" value={username} maxLength={80} onChange={e => setUsername(e.target.value)} /></Field>
        <Field title="密码" hint={source ? '留空保留已保存的密码' : '用于 DataX 同步的账号须有非空密码'}>
          <input type="password" autoComplete="new-password" maxLength={256} value={password} onChange={e => setPassword(e.target.value)} /></Field>
      </>}
      {panel.kind === 'layers' && <>
        <Field title="分层编码" required><input required value={code} maxLength={32} placeholder="如 ODS" onChange={e => setCode(e.target.value.toUpperCase())} /></Field>
        <Field title="排序" required wide hint="数字较小的分层排在前面">
          <input type="number" min="0" max="99999" required value={sortOrder} onChange={e => setOrder(Number(e.target.value))} /></Field>
      </>}
      <Field title="说明" wide><textarea rows={3} maxLength={500} value={description} onChange={e => setDescription(e.target.value)} placeholder="选填" /></Field>
      {moving && <div className="full">
        {impact.loading && <small>正在核对关联资产、任务和工作流…</small>}
        <ErrorBox message={impact.error} retry={impact.reload} />
        {impact.data && !impact.error && <>
          <div className="note">
            <strong>数据源变更影响</strong>　<button type="button" className="link" disabled={impact.busy}
              onClick={() => { clearReview(); impact.reload() }}>刷新</button>
            <div>{impact.data.endpoint} → {endpoint}</div>
            <ImpactList label="关联资产" rows={impact.data.assets} />
            <ImpactList label="同步任务" rows={impact.data.tasks} />
            <ImpactList label="工作流" rows={impact.data.workflows} />
            {!!impact.data.incrementalTasks.length && <div>请逐项核对增量位点。保留位点可能漏掉历史记录，起点前移可能重复写入。保存不会自动补数据。</div>}
          </div>
          {!impact.data.busy && impact.data.incrementalTasks.map(task =>
            <div className="note" key={task.id}>
              <strong>{task.name} #{task.id} · {task.direction === 'BOTH' ? '来源和目标' : task.direction === 'SOURCE' ? '来源' : '目标'}变更</strong>
              <div>{findName(sources, task.sourceId)}.{task.sourceTable} → {findName(sources, task.targetId)}.{task.targetTable}</div>
              <div>{task.syncMode === 'TIME' ? '时间增量' : '数字增量'} · {task.watermarkColumn} · 当前位点 {task.watermark}</div>
              <CursorFields current={task} next={task} value={choices[task.id]} change={value => {
                confirm('')
                choose({ ...choices, [task.id]: value })
              }} />
            </div>)}
          {impact.data.busy ? <ErrorBox message="关联任务或工作流正在运行、等待重试或补数据，请结束后刷新。" />
            : !!key && <label className="check"><input type="checkbox" disabled={!decisions || impact.busy} checked={confirmed === key}
              onChange={e => confirm(e.target.checked ? key : '')} />我已核对关联范围，确认切换数据源地址</label>}
        </>}
      </div>}
    </div>
  </Modal>
}

function ImpactList({ label, rows }: { label: string, rows: SourceImpact['tasks'] }) {
  return <div><strong>{label}（{rows.length}）</strong>{rows.map(row => row.name + ' #' + row.id).join('、')}</div>
}

export function Projects() {
  const { projects, projectId, selectProject, show } = useWorkspace()
  const [query, search] = useState('')
  const rows = projects.filter(p => matches(query, p.name, p.description))
  return <section className="card">
    <div className="toolbar"><SearchBox value={query} set={search} placeholder="搜索工作空间名称或说明" /><span className="total">{rows.length} 个工作空间</span></div>
    <Grid headers={['工作空间名称', '说明', '创建时间', '更新时间', '操作']}
      empty={!rows.length && (query.trim()
        ? <Empty action={<button type="button" onClick={() => search('')}>清除搜索</button>}>未找到匹配的工作空间</Empty>
        : <Empty>暂无工作空间</Empty>)}>
      {rows.map(p => <tr key={p.id}>
        <td><button className="link name" onClick={() => selectProject(p.id)}>{p.name}</button>
          {p.id === projectId && <span className="badge blue">当前工作空间</span>}</td>
        <td><span className="clip" title={p.description}>{p.description || '—'}</span></td>
        <td>{date(p.addedTime)}</td><td>{date(p.lastModifiedTime)}</td>
        <td><div className="actions"><button className="link" onClick={() => selectProject(p.id)}>概览</button>
          <button className="link" onClick={() => show({ kind: 'projects', item: p })}>编辑</button><Delete resource="projects" item={p} /></div></td>
      </tr>)}
    </Grid>
  </section>
}

function Test({ source }: { source: Source }) {
  const { notify } = useWorkspace()
  const [busy, setBusy] = useState(false)
  async function test() {
    setBusy(true)
    try {
      const message = await request<string>('/sources/' + source.id + '/test', 'POST')
      notify(source.name + ' · ' + (message || '连接成功'))
    } catch (err) {
      notify(reason(err), true)
    } finally {
      setBusy(false)
    }
  }
  return <button className="link" disabled={busy} onClick={test}>{busy && <LoaderCircle className="spin" size={14} />}测试连接</button>
}

export function Sources() {
  const { sources, show } = useWorkspace()
  const [query, search] = useState('')
  const rows = sources.filter(s => matches(query, s.name, s.host, dbLabel(s), databaseLabel(s), s.description))
  return <section className="card">
    <div className="toolbar"><SearchBox value={query} set={search} placeholder="搜索名称、类型、主机或数据库" /><span className="total">{rows.length} 个数据源</span></div>
    <Grid headers={['数据源名称', '类型', '主机和端口', '数据库 / 模式', '用户名', '操作']}
      empty={!rows.length && <Empty>{query ? '未找到相关数据源' : '新建 MySQL 或 PostgreSQL 数据源后，即可浏览和登记表。'}</Empty>}>
      {rows.map(s => <tr key={s.id}>
        <td><button className="link name" onClick={() => show({ kind: 'schema', source: s })}><Database size={16} />{s.name}</button>
          {s.description && <small className="sub clip" title={s.description}>{s.description}</small>}</td>
        <td><span className={'badge ' + (s.dbType === 'POSTGRESQL' ? 'tint-2' : 'blue')}>{dbLabel(s)}</span></td>
        <td>{s.host}:{s.port}</td><td>{databaseLabel(s)}</td><td>{s.username}</td>
        <td><div className="actions"><Test source={s} /><button className="link" onClick={() => show({ kind: 'schema', source: s })}>查看表</button>
          <BatchButton sourceId={s.id} compact />
          <button className="link" onClick={() => show({ kind: 'sources', item: s })}>编辑</button><Delete resource="sources" item={s} /></div></td>
      </tr>)}
    </Grid>
  </section>
}

function Sample({ sourceId, table }: { sourceId: number, table: string }) {
  const sample = useQuery<Record<string, unknown>[]>(tablePath(sourceId, table, 'preview'))
  const rows = sample.data || []
  const keys = Object.keys(rows[0] || {})
  if (sample.error) return <ErrorBox message={sample.error} retry={sample.reload} />
  if (sample.loading) return <Loading />
  if (!rows.length) return <Empty>表中暂无数据</Empty>
  return <Grid headers={keys}>{rows.map((r, idx) => <tr key={idx}>{keys.map(k =>
    <td key={k}>{r[k] == null ? <i className="muted">NULL</i> :
      <span className="sample-value">{String(r[k])}</span>}</td>)}</tr>)}</Grid>
}

function SchemaTable({ sourceId, table }: { sourceId: number, table: string }) {
  const columns = useQuery<Column[]>(tablePath(sourceId, table))
  if (columns.error) return <ErrorBox message={columns.error} retry={columns.reload} />
  if (columns.loading) return <Loading />
  return <Grid headers={['字段名', '类型', '允许为空', '注释']} empty={!columns.data?.length && <Empty>暂无字段</Empty>}>
    {columns.data?.map(c => <tr key={c.name}><td>{c.name} {c.primaryKey && <span title="主键" className="key"><KeyRound size={13} /></span>}</td>
      <td>{c.type}</td><td>{c.nullable ? '是' : '否'}</td><td>{c.comment || '—'}</td></tr>)}
  </Grid>
}

function Side({ sourceId, table }: { sourceId: number, table: string }) {
  const { assets, layers, sources, show } = useWorkspace()
  const asset = assets.find(a => a.sourceId === sourceId && a.tableName === table)
  const layer = layers.find(l => l.id === asset?.layerId)
  const source = sources.find(s => s.id === sourceId)
  return <button className="lineage-side" disabled={!source} type="button" onClick={() => source && show({ kind: 'schema', source, table })}>
    <span className="muted">{layer?.code || '未分层'} · {source?.name}</span>
    <strong>{asset?.name || table}</strong>
    {asset && <small>{table}</small>}
  </button>
}

function Lineage({ tasks }: { tasks: Task[] }) {
  const { show } = useWorkspace()
  if (!tasks.length) return <Empty>此表尚未关联同步任务</Empty>
  return <div className="lineage-list">{tasks.map(t => <div className="lineage" key={t.id}>
    <div className="lineage-sources">{taskSources(t).map(table =>
      <Side key={table} sourceId={t.sourceId} table={table} />)}
      {!taskSources(t).length && <span className="muted">SQL 查询结果</span>}
    </div>
    <ArrowRight size={18} />
    <button type="button" className="lineage-task" onClick={() => show({ kind: 'job', task: t })}>
      <Waypoints size={16} /><span>{t.name}{t.mappingMode === 'SQL' && <small className="sub">SQL 映射</small>}</span></button>
    <ArrowRight size={18} /><Side sourceId={t.targetId} table={t.targetTable} />
  </div>)}</div>
}

export function Schema({ panel }: { panel: Extract<Panel, { kind: 'schema' }> }) {
  const { assets, sources, tasks, show } = useWorkspace()
  const { source, table } = panel
  const list = useQuery<string[]>(tables(source.id))
  const [selected, select] = useState(table)
  const [tab, switchTab] = useState(0)
  const value = selected || list.data?.[0] || ''
  const identify = tableIdentity(sources)
  const current = identify(source.id, value)
  const linked = tasks.filter(t => identify(t.targetId, t.targetTable) === current
    || taskSources(t).some(name => identify(t.sourceId, name) === current))
  const asset = assets.find(a => a.sourceId === source.id && a.tableName === value)
  return <Modal size="wide" title={'表详情 · ' + source.name}
    actions={value && <button type="button" className="primary" onClick={() =>
      show({ kind: 'assets', item: asset, sourceId: source.id, tableName: value })}>{asset ? '编辑登记' : '登记到目录'}</button>}>
    <div className="toolbar plain"><span className="db-ident"><Database size={16} />{dbLabel(source)} · {databaseLabel(source)}</span>
      <TableSelect value={value} set={select} tables={list.data} loading={list.loading} disabled={!list.data?.length} />
      {list.data && <span className="total">{list.data.length} 张表</span>}</div>
    <ErrorBox message={list.error} retry={list.reload} />
    {value ? <>
      <div className="tabs">{['字段结构', '数据预览（前 20 行）', '数据血缘（' + linked.length + '）'].map((t, i) =>
        <button type="button" key={t} className={tab === i ? 'active' : ''} onClick={() => switchTab(i)}>{t}</button>)}</div>
      {tab === 0 ? <SchemaTable sourceId={source.id} table={value} /> :
        tab === 1 ? <Sample sourceId={source.id} table={value} /> : <Lineage tasks={linked} />}
    </> : !list.loading && !list.error && <Empty>当前数据库暂无可用表</Empty>}
  </Modal>
}

export function Layers() {
  const { layers, assets, show, navigate } = useWorkspace()
  return <section className="card">
    <div className="toolbar"><h3>分层结构</h3><span className="total">{layers.length} 个分层</span></div>
    {!layers.length && <Empty>请先新建数据分层</Empty>}
    {layers.map(layer => <div className="layer-row" key={layer.id}>
      <span className="layer-code"><Boxes size={18} />{layer.code}</span>
      <div className="layer-info"><strong>{layer.name}</strong><small className="sub">{layer.description || '暂无说明'}</small></div>
      <span className="muted">排序 {layer.sortOrder}</span>
      <button className="link" onClick={() => navigate('assets', layer.id)}>{assets.filter(a => a.layerId === layer.id).length} 张表 <ArrowRight size={15} /></button>
      <div className="actions"><button className="link" onClick={() => show({ kind: 'assets', layerId: layer.id })}>登记表</button>
        <button className="icon" title="编辑分层" onClick={() => show({ kind: 'layers', item: layer })}><Pencil size={15} /></button>
        <Delete resource="layers" item={layer} /></div>
    </div>)}
  </section>
}

export function Assets({ layerId, selectLayer }: { layerId: number, selectLayer: (id: number) => void }) {
  const { sources, layers, assets, show } = useWorkspace()
  const [query, search] = useState('')
  const [source, setSource] = useState(0)
  const rows = assets.filter(a => (!layerId || a.layerId === layerId) && (!source || a.sourceId === source) &&
    matches(query, a.name, a.tableName, a.description))
  function open(a: Asset) {
    const s = sources.find(s => s.id === a.sourceId)
    if (s) show({ kind: 'schema', source: s, table: a.tableName })
  }
  return <section className="card">
    <div className="toolbar">
      <SearchBox value={query} set={search} placeholder="搜索名称、表名或说明" />
      <select aria-label="筛选分层" value={layerId} onChange={e => selectLayer(Number(e.target.value))}><option value={0}>全部分层</option>
        {layers.map(l => <option key={l.id} value={l.id}>{l.code} · {l.name}</option>)}</select>
      <select aria-label="筛选数据源" value={source} onChange={e => setSource(Number(e.target.value))}><option value={0}>全部数据源</option>
        {sources.map(s => <option key={s.id} value={s.id}>{s.name}</option>)}</select>
      <BatchButton sourceId={source} />
      <span className="total">{rows.length} 张表</span>
    </div>
    <Grid headers={['显示名称', '分层', '数据源', '物理表', '更新时间', '操作']}
      empty={!rows.length && <Empty action={!assets.length && <Add click={() => show({ kind: 'assets', layerId })}>登记表</Add>}>
        {assets.length ? '没有符合条件的数据表' : '登记物理表后，可在目录中查看结构、数据预览和血缘。'}</Empty>}>
      {rows.map(a => <tr key={a.id}><td><button className="link name" onClick={() => open(a)}><FileSpreadsheet size={16} />{a.name}</button>
        {a.description && <small title={a.description} className="sub clip">{a.description}</small>}</td>
        <td><span className="badge blue">{layers.find(l => l.id === a.layerId)?.code || '—'}</span></td>
        <td>{findName(sources, a.sourceId)}</td><td>{a.tableName}</td><td>{date(a.lastModifiedTime)}</td>
        <td><div className="actions">
          <button className="link" onClick={() => open(a)}>详情</button>
          <button className="link" onClick={() => show({ kind: 'tasks', asset: a })}>作为来源</button>
          <button className="link" onClick={() => show({ kind: 'tasks', asset: a, asTarget: true })}>作为目标</button>
          <button className="link" onClick={() => show({ kind: 'assets', item: a })}>编辑</button>
          <Delete resource="assets" item={a} />
        </div></td></tr>)}
    </Grid>
  </section>
}
