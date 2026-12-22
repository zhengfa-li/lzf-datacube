import { useState } from 'react'
import { ArrowRight, CheckCircle2, Files, Table2, TriangleAlert } from 'lucide-react'
import { request, tables, useQuery, type Mapping } from './api'
import { Empty, ErrorBox, Field, Loading, Modal, SearchBox, SourceSelect } from './ui'
import { findName, matches, useWorkspace } from './workspace'
import './batch.css'

type Item = { sourceTable: string, targetTable: string, taskName: string }
interface Row extends Item {
  action: 'CREATE' | 'EXISTING' | 'BLOCKED'
  ddl: string
  mappings: Mapping[]
  warnings: string[]
  message: string
  success: boolean
  taskId?: number
}
type Report = { token: string, items: Row[] }
const limit = 50

export function BatchButton({ sourceId, compact }: { sourceId?: number, compact?: boolean }) {
  const { show } = useWorkspace()
  return <button className={compact ? 'link' : 'batch-button'} type="button" onClick={() => show({ kind: 'batch', sourceId })}>
    <Files size={15} />批量建任务</button>
}

export function BatchEditor({ initialSource }: { initialSource?: number }) {
  const { sources, projectId, refresh, show, navigate } = useWorkspace()
  const [sourceId, setSource] = useState(initialSource || 0)
  const [targetId, setTarget] = useState(0)
  const [mode, setMode] = useState('insert')
  const [prefix, setPrefix] = useState('')
  const [selection, setSelection] = useState(new Map<string, Partial<Item>>())
  const [query, setQuery] = useState('')
  const [selectedOnly, filterSelected] = useState(false)
  const [preview, setPreview] = useState<Report>()
  const [receipt, setReceipt] = useState<Report>()
  const [confirmed, confirm] = useState(false)
  const [committing, setCommitting] = useState(false)
  const from = useQuery<string[]>(tables(sourceId))
  const to = useQuery<string[]>(tables(targetId))
  const list = from.data?.filter(name => matches(query, name) && (!selectedOnly || selection.has(name))) || []
  const targetLimit = sources.find(s => s.id === targetId)?.dbType === 'POSTGRESQL' ? 63 : 64

  function row(name: string) {
    const edited = selection.get(name)
    const targetTable = edited?.targetTable ?? prefix + name
    return { sourceTable: name, targetTable, taskName: edited?.taskName ?? '同步_' + targetTable }
  }
  function change(name: string, patch?: Partial<Item>) {
    const next = new Map(selection)
    if (patch) next.set(name, { ...next.get(name), ...patch })
    else next.delete(name)
    setSelection(next)
  }
  function chooseFiltered() {
    const next = new Map(selection)
    for (const table of list) {
      if (next.size >= limit) break
      if (!next.has(table)) next.set(table, {})
    }
    setSelection(next)
  }
  function back() {
    setPreview(undefined)
    setReceipt(undefined)
    confirm(false)
  }
  const items = [...selection.keys()].map(row)
  const payload = { projectId, sourceId, targetId, writeMode: mode, items }
  const report = receipt || preview
  const ready = report?.items.filter(r => r.success) || []
  const creating = ready.filter(r => r.action === 'CREATE').length
  const step = receipt ? 2 : preview ? 1 : 0
  const available = !!sourceId && !!targetId && !!items.length
  async function submit() {
    if (!preview) {
      setPreview(await request<Report>('/tasks/batch/preview', 'POST', payload))
      return
    }
    if (!confirmed || !preview.token) return
    setCommitting(true)
    try {
      setReceipt(await request<Report>('/tasks/batch/confirm', 'POST', { ...payload, token: preview.token }))
      refresh()
      to.reload()
    } finally {
      setCommitting(false)
    }
  }
  function retryFailed() {
    const failed = receipt?.items.filter(item => !item.success) || []
    setSelection(new Map(failed.map(item => [item.sourceTable, selection.get(item.sourceTable) || {}])))
    filterSelected(true)
    setQuery('')
    back()
  }
  return <Modal key={step} size="wide" title="批量生成同步任务" submit={receipt ? undefined : submit}
    disabled={preview ? !confirmed || !preview.token || !ready.length : !available}
    label={preview ? '确认生成 ' + ready.length + ' 个任务' : '预览建表与任务'}
    actions={receipt ? <>
      {ready.length < receipt.items.length && <button type="button" onClick={retryFailed}>调整失败项</button>}
      <button className="primary" type="button" onClick={() => { show(null); navigate('tasks') }}>查看同步任务</button>
    </> : preview && <button type="button" disabled={committing} onClick={back}>返回调整</button>}>
    <div className="batch-steps">{['选择表', '核对建表与映射', '生成结果'].map((name, index) =>
      <span key={name} aria-current={step === index ? 'step' : undefined}>
        {step > index ? <CheckCircle2 size={15} /> : <b>{index + 1}</b>}{name}
      </span>)}</div>
    {!report ? <>
      <div className="form-grid">
        <Field title="来源数据源" required><SourceSelect value={sourceId} set={id => {
          setSource(id)
          setSelection(new Map())
          setQuery('')
          filterSelected(false)
        }} /></Field>
        <Field title="目标数据源" required><SourceSelect value={targetId} set={setTarget} /></Field>
        <Field title="目标表名前缀" hint="自动应用到未单独改名的表。">
          <input value={prefix} maxLength={targetLimit} placeholder="例如 ods_，留空使用原表名"
            pattern="[a-zA-Z0-9_]*" title="仅限英文、数字和下划线" onChange={e => setPrefix(e.target.value)} />
        </Field>
        <Field title="写入方式" hint="每表生成一个全量手动任务，保存后不会自动运行。">
          <select value={mode} onChange={e => setMode(e.target.value)}>
            <option value="insert">追加写入</option><option value="update">插入或更新</option>
          </select>
        </Field>
      </div>
      <ErrorBox message={to.error} retry={to.reload} />
      <div className="toolbar plain batch-filters">
        <SearchBox value={query} set={setQuery} placeholder="搜索来源表" />
        <button type="button" onClick={chooseFiltered} disabled={!list.length || selection.size >= limit}>选中筛选结果</button>
        <button type="button" className="link" onClick={() => { setSelection(new Map()); filterSelected(false) }}
          disabled={!selection.size}>清空</button>
        <label className="check"><input type="checkbox" checked={selectedOnly} onChange={e => filterSelected(e.target.checked)} />只看已选</label>
        <span className="total">已选 {items.length} / {limit} 张</span>
      </div>
      <ErrorBox message={from.error} retry={from.reload} />
      <datalist id="batch-targets">{to.data?.map(name => <option value={name} key={name} />)}</datalist>
      {!sourceId ? <p className="note">请先选择来源和目标数据源。可以复用已有表，也可以预览并确认创建新表。</p>
        : from.loading ? <Loading /> : !from.error && (list.length ? <div className="batch-list">
          <div className="batch-row batch-heading"><span>来源表</span><span>目标表（可修改）</span><span>任务名称</span></div>
          {list.map(name => {
            const checked = selection.has(name)
            const current = row(name)
            return <div key={name} className={'batch-row' + (checked ? ' chosen' : '')}>
              <label className="check"><input type="checkbox" checked={checked} disabled={!checked && selection.size >= limit}
                onChange={e => change(name, e.target.checked ? {} : undefined)} /><span>{name}</span></label>
              {checked ? <>
                <input aria-label={name + ' 的目标表'} list="batch-targets" value={current.targetTable} required maxLength={targetLimit}
                  onChange={e => change(name, { targetTable: e.target.value })} />
                <input aria-label={name + ' 的任务名称'} value={current.taskName} required maxLength={80}
                  onChange={e => change(name, { taskName: e.target.value })} />
              </> : <><small>{current.targetTable}</small><small>{current.taskName}</small></>}
            </div>
          })}
        </div> : <Empty>没有符合条件的来源表</Empty>)}
      <small className="sub">单批最多选择 50 张表。预览不会执行建表或写入任务。</small>
    </> : <>
      <div className="batch-summary">
        <strong>{findName(sources, sourceId)}</strong><ArrowRight size={15} /><strong>{findName(sources, targetId)}</strong>
        <span className="badge blue">{mode === 'insert' ? '追加' : '插入或更新'}</span>
        <small className="total">{receipt ? '已生成' : '可生成'} {ready.length} 个任务 · {receipt ? '失败' : '跳过'} {report.items.length - ready.length} 项</small>
      </div>
      {!receipt && <p className="note">预计新建 {creating} 张表，复用 {ready.length - creating} 张已有表。新表补齐六个审计字段，仅保留主键索引，不复制源表函数和默认表达式。已有表结构保持不变。</p>}
      {report.items.map(item => <ReportItem key={item.sourceTable} row={item} done={!!receipt} />)}
      {preview && !receipt && !!ready.length && <>
        <p className="batch-permissions">需有来源和目标表的读取权限，新建表另需 CREATE 权限。同步运行需 INSERT 权限，更新模式还需 UPDATE 权限。若建表成功但任务保存失败，目标表将保留。</p>
        <label className="check batch-confirm"><input type="checkbox" checked={confirmed} onChange={e => confirm(e.target.checked)} />
          已核对映射和建表语句，确认仅执行可生成的项目。预览有效期为 10 分钟。</label>
      </>}
    </>}
  </Modal>
}

function ReportItem({ row, done }: { row: Row, done: boolean }) {
  const label = row.success ? done ? '已生成' : row.action === 'CREATE' ? '新建表' : '复用表' : done ? '未生成' : '跳过'
  return <article className="batch-result">
    <div className="batch-summary"><Table2 size={15} />
      <strong>{row.sourceTable}</strong><ArrowRight size={14} /><strong>{row.targetTable}</strong>
      <span className={'badge ' + (row.success ? done ? 'SUCCEEDED' : 'blue' : 'FAILED')}>{label}</span>
      <small className="total">{row.taskName}{row.taskId ? ' · #' + row.taskId : ''}</small>
    </div>
    <p className={row.success ? 'muted' : 'problem'}>{row.message}</p>
    {!!row.warnings.length && <details className="batch-caution"><summary><TriangleAlert size={14} /> {row.warnings.length} 项提醒</summary>
      <ul>{row.warnings.map((w, i) => <li key={i}>{w}</li>)}</ul></details>}
    {!done && !!row.ddl && <details><summary>查看建表 SQL</summary><pre>{row.ddl}</pre></details>}
    {!done && !!row.mappings.length && <details><summary>查看 {row.mappings.length} 对同名映射</summary>
      <div className="batch-pairs">{row.mappings.map(m => <code key={m.source}>{m.source} → {m.target}</code>)}</div>
    </details>}
  </article>
}
