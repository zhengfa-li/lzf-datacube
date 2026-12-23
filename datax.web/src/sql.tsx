import { useEffect, useRef, useState } from 'react'
import { ArrowRight, CheckCircle2, Database, Info, ListChecks, LoaderCircle, Play, Table2, TriangleAlert, X } from 'lucide-react'
import { dbLabel, reason, request, tablePath, tables, taskSources, useQuery, type Column, type Mapping, type SqlInspection, type SqlPreview, type Task } from './api'
import { ErrorBox, Field, SourceSelect } from './ui'
import { useWorkspace } from './workspace'
import { businessYesterday } from './taskSchedule'
import { issueLabels, sqlIssueSummary } from './sqlIssues'
import './sql.css'

type SqlInput = Pick<Task, 'projectId' | 'sourceId' | 'targetId' | 'targetTable' | 'writeMode'>
type Checked = SqlInspection & { key: string, writeMode: Task['writeMode'], changed?: boolean }

function selection(input: SqlInput, query: string) {
  return JSON.stringify([input.projectId, input.sourceId, query.trim(), input.targetId, input.targetTable])
}

// 结果列只属于当次查询和目标表。切换配置时隐藏旧结果，撤销编辑时可以恢复原映射。
export function useSqlMapping(active: boolean, item: Task | undefined, input: SqlInput) {
  const saved = item?.mappingMode === 'SQL' ? item : undefined
  const [query, setQuery] = useState(saved?.querySql || '')
  const [result, setResult] = useState<Checked | undefined>(() => saved ? {
    key: selection(saved, saved.querySql), writeMode: saved.writeMode, columns: [],
    sourceTables: taskSources(saved), mappings: saved.mappings || [], warnings: saved.warnings || [], issues: saved.issues,
  } : undefined)
  const key = selection(input, query)
  const current = result?.key === key ? result : undefined
  const mappings = current?.mappings || []
  const [busy, setBusy] = useState(false)
  const [failure, setFailure] = useState<{ message: string, auto: boolean }>()
  const pending = useRef<AbortController | null>(null)
  useEffect(() => {
    setBusy(false)
    setFailure(undefined)
    return () => {
      pending.current?.abort()
      pending.current = null
    }
  }, [key, input.writeMode, active])

  const ready = !!(input.sourceId && input.targetId && input.targetTable && query.trim())
  async function inspect(auto = false) {
    if (!active || !ready || pending.current) return
    const controller = new AbortController()
    pending.current = controller
    setBusy(true)
    setFailure(undefined)
    try {
      const checked = await request<SqlInspection>('/tasks/sql-inspection', 'POST', {
        ...input, querySql: query.trim(), mappings: auto ? [] : mappings,
      }, controller.signal)
      if (!controller.signal.aborted) setResult({ ...checked, key, writeMode: input.writeMode })
    } catch (err) {
      if (!controller.signal.aborted) setFailure({ message: reason(err), auto })
    } finally {
      if (pending.current === controller) {
        pending.current = null
        setBusy(false)
      }
    }
  }

  function map(rows: Mapping[]) {
    if (!current || busy) return
    setResult({ ...current, mappings: rows, changed: true })
    setFailure(undefined)
  }

  const changed = !!current && (current.changed || current.writeMode !== input.writeMode)
  return { query, setQuery, ready, busy, failure, current, changed, mappings, inspect, map }
}

export function SqlSource({ sourceId, table, change, browse }: {
  sourceId: number, table: string, change: (id: number) => void, browse: (name: string) => void
}) {
  const list = useQuery<string[]>(tables(sourceId))
  const source = useWorkspace().sources.find(s => s.id === sourceId)
  return <div className="endpoint">
    <div className="db-ident"><Database size={15} />来源{source && ' · ' + dbLabel(source)}</div>
    <Field title="数据源" required><SourceSelect value={sourceId} set={change} /></Field>
    <Field title="浏览来源表（选填）">
      <select disabled={!sourceId || list.loading} value={table} onChange={e => browse(e.target.value)}>
        <option value="">{list.loading ? '加载中…' : '选择一张表，查看字段或插入 SQL'}</option>
        {list.data?.map(name => <option value={name} key={name}>{name}</option>)}
      </select>
    </Field>
    <ErrorBox message={list.error} retry={list.reload} />
  </div>
}

export function SqlWarnings({ result, saved }: { result: Pick<SqlInspection, 'warnings' | 'issues'>, saved?: boolean }) {
  const { warnings, issues } = result
  const summary = sqlIssueSummary(result)
  if (!summary) return null
  const level = issues?.[0]?.level
  const Icon = level === 'INFO' ? Info : TriangleAlert
  const action = !level ? '请重新校验映射' : level === 'BLOCKING'
    ? (saved ? '修复阻断项后才能运行或启用调度' : '未参与定时调度的任务可先保存，修复阻断项后才能运行或启用调度') : '不阻止运行'
  return <div className="sql-warnings" role="status" data-level={level}>
    <Icon size={17} />
    <div><strong>{summary} · {action}</strong>
      <ul>{issues?.length ? issues.map(({ level: severity, message }, index) =>
        <li key={index}><b data-level={severity}>{issueLabels[severity]}</b>{message}</li>) :
        warnings.map((message, index) => <li key={index}>{message}</li>)}</ul>
    </div>
  </div>
}

const example = 'SELECT o.id, o.total, c.name AS customer_name\nFROM orders o\nJOIN customers c ON o.customer_id = c.id'
const variables = [
  ['bizdate', '业务日期，默认昨天'], ['today', '调度日'], ['month_start', '业务月首日'], ['next_day', '业务日期次日'],
]

function usePreview(projectId: number, sourceId: number, query: string) {
  const [businessDate, setBusinessDate] = useState(() => businessYesterday())
  const [data, setData] = useState<SqlPreview>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const pending = useRef<AbortController | null>(null)
  useEffect(() => {
    setBusy(false)
    setData(undefined)
    setError('')
    return () => {
      pending.current?.abort()
      pending.current = null
    }
  }, [projectId, sourceId, query, businessDate])
  async function run() {
    if (!sourceId || !query.trim() || pending.current) return
    const controller = new AbortController()
    pending.current = controller
    setBusy(true)
    setError('')
    setData(undefined)
    try {
      const preview = await request<SqlPreview>('/tasks/sql-preview', 'POST', {
        projectId, sourceId, querySql: query.trim(), businessDate: businessDate || undefined,
      }, controller.signal)
      if (!controller.signal.aborted) setData(preview)
    } catch (err) {
      if (!controller.signal.aborted) setError(reason(err))
    } finally {
      if (pending.current === controller) {
        pending.current = null
        setBusy(false)
      }
    }
  }
  return { data, error, busy, run, businessDate, setBusinessDate, close: () => setData(undefined) }
}

function PreviewTable({ result, close }: { result: SqlPreview, close: () => void }) {
  return <div className="sql-preview">
    <div className="sql-actions" role="status">
      <strong>试运行结果</strong><span>{result.truncated ? '仅显示前 ' : ''}{result.rows.length} 行 · {result.elapsedMs} ms</span>
      <span className="spacer" /><button type="button" className="icon" aria-label="收起试运行结果" onClick={close}><X size={15} /></button>
    </div>
    <div className="scroll-x">
      <table><thead><tr>{result.columns.map((c, i) => <th key={i}>{c.name}<small className="sub">{c.type}</small></th>)}</tr></thead>
        <tbody>
          {result.rows.length === 0 && <tr><td colSpan={result.columns.length}>查询成功，没有匹配的数据。</td></tr>}
          {result.rows.map((row, i) => <tr key={i}>{row.map((cell, j) => <td key={j}>
            {cell == null ? <i className="muted">NULL</i> : <span className="sample-value">{cell}</span>}
          </td>)}</tr>)}
        </tbody>
      </table>
    </div>
  </div>
}
type SqlModel = ReturnType<typeof useSqlMapping>

export function SqlEditor({ model, sourceId, table, targets }: {
  model: SqlModel, sourceId: number, table: string, targets: Column[]
}) {
  const { query, setQuery, ready, busy, failure, current, changed, inspect } = model
  const { projectId, sources } = useWorkspace()
  const postgres = sources.find(s => s.id === sourceId)?.dbType === 'POSTGRESQL'
  const delimiter = postgres ? '"' : '`'
  const quote = (name: string) => delimiter + name.replaceAll(delimiter, delimiter + delimiter) + delimiter
  const preview = usePreview(projectId, sourceId, query)
  const columns = useQuery<Column[]>(tablePath(sourceId, table))
  const input = useRef<HTMLTextAreaElement>(null)
  const numbers = useRef<HTMLDivElement>(null)
  const lines = query.split('\n').length
  const [limit, setLimit] = useState(false)

  function insert(snippet: string) {
    const editor = input.current
    if (!editor) return
    const { selectionStart: start, selectionEnd: end } = editor
    const value = query.slice(0, start) + snippet + query.slice(end)
    setLimit(value.length > editor.maxLength)
    if (value.length > editor.maxLength) return
    setQuery(value)
    editor.focus()
    requestAnimationFrame(() => {
      if (input.current === editor && editor.value === value) {
        editor.setSelectionRange(start + snippet.length, start + snippet.length)
      }
    })
  }

  function template() {
    const fields = columns.data?.map(c => quote(c.name)).join(',\n    ') || '*'
    insert('SELECT\n    ' + fields + '\nFROM ' + quote(table))
  }

  return <section className="sql-editor">
    <div className="toolbar plain">
      <h3><label htmlFor="query-sql">查询 SQL</label></h3>
      <span className="sql-help">同库表可用 JOIN 关联，含 valid 的表自动过滤无效记录。中文别名请用{postgres ? '双引号' : '反引号'}包裹。</span>
    </div>
    <div className="sql-frame">
      {!!sourceId && table && <div className="sql-assist">
        <div className="sql-table-tools">
          <button type="button" className="link" title={'在光标处插入表名 ' + table} onClick={() => insert(quote(table))}>
            <Table2 size={15} /><span>{table}</span></button>
          <small>{columns.loading ? '加载中…' : '点击表名或字段插入'}</small>
          {!query && <button type="button" className="link" onClick={template} disabled={columns.loading}>生成 SELECT</button>}
        </div>
        <ErrorBox message={columns.error} retry={columns.reload} />
        {!!columns.data?.length && <div className="sql-columns">
          {columns.data.map(c => <button type="button" key={c.name}
            title={[c.type, c.primaryKey && '主键', c.comment].filter(Boolean).join(' · ')}
            onClick={() => insert(quote(c.name))}>{c.name}</button>)}
        </div>}
      </div>}
      <div className="sql-variables">
        <small>日期参数</small>
        {variables.map(([key, label]) => <button key={key} type="button" title={label} onClick={() => insert('${' + key + '}')}>
          {'${' + key + '}'}
        </button>)}
        <small>自动加单引号</small>
        <details className="sql-vars-guide">
          <summary>日期含义</summary>
          <p>业务日期默认取调度日前一天。试运行可以单独指定业务日期，补数据按所选日期逐天计算。</p>
          <p>{variables.map(([key, label]) => <span key={key}><code>{'${' + key + '}'}</code> {label} </span>)}</p>
          <code>{'WHERE updated_at >= ${bizdate} AND updated_at < ${next_day}'}</code>
        </details>
      </div>
      <div className="sql-code">
        <div aria-hidden="true" ref={numbers}>{Array.from({ length: lines }, (_, i) => i + 1).join('\n')}</div>
        <textarea ref={input} id="query-sql" rows={6} value={query} required maxLength={16000} wrap="off"
          spellCheck={false} autoComplete="off" placeholder={example}
          onChange={e => { setQuery(e.target.value); setLimit(false) }}
          onScroll={e => { if (numbers.current) numbers.current.scrollTop = e.currentTarget.scrollTop }}
          onKeyDown={e => {
            if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
              e.preventDefault()
              if (ready) void inspect()
              else void preview.run()
            }
          }} />
      </div>
      <div className="sql-actions">
        <label className="sql-date">试跑业务日期<input type="date" value={preview.businessDate}
          onChange={e => preview.setBusinessDate(e.target.value)} /></label>
        <span className="spacer" />
        <small>{ready ? 'Ctrl + Enter 校验' : '试运行无需目标表，最多 100 行'}</small>
        <button type="button" className="sql-check" disabled={!sourceId || !query.trim() || preview.busy} onClick={preview.run}>
          {preview.busy ? <LoaderCircle size={15} className="spin" /> : <Play size={14} />}试运行</button>
        <button type="button" className="sql-check" disabled={!ready || busy} onClick={() => void inspect()}>
          {busy ? <LoaderCircle size={15} className="spin" /> : <ListChecks size={16} />}{busy ? '校验中…' : '校验 SQL'}</button>
      </div>
    </div>
    <ErrorBox message={preview.error} retry={preview.run} />
    {preview.data && <PreviewTable result={preview.data} close={preview.close} />}
    {limit && <ErrorBox message="插入后将超过 16,000 字，请减少字段或缩短 SQL。" />}
    <ErrorBox message={failure?.message} retry={() => void inspect(failure?.auto)} />
    {current ? <>
      <div className="sql-meta" role="status">
        {changed || failure ? <span>请重新校验</span> :
          current.warnings?.length ? <span>映射校验结果</span> : <span className="ok"><CheckCircle2 size={15} />
            {current.columns.length ? '校验通过' : '已保存的映射'}</span>}
        <span>来源表 {current.sourceTables.length} 张</span>
        {current.sourceTables.map(t => <code key={t}>{t}</code>)}
      </div>
      {!changed && !failure && <SqlWarnings result={current} />}
      {!!current.mappings.length && <SqlRows model={model} targets={targets} />}
    </> : <p className="sql-help">校验后可将查询结果逐列映射到目标表。直接保存时按同名字段匹配，修改 SQL 后需重新匹配。</p>}
  </section>
}

function SqlRows({ model, targets }: { model: SqlModel, targets: Column[] }) {
  const { current, mappings, inspect, map, busy } = model
  const targetNames = new Set(targets.map(column => column.name))
  const assigned = mappings.filter(m => targetNames.has(m.target)).length
  function change(index: number, target: string) {
    map(mappings.map((m, i) => i === index ? { ...m, target } : m))
  }
  return <>
    <div className="toolbar plain">
      <h3>查询结果映射</h3>
      <small>已匹配 {assigned} / {mappings.length} 组</small>
      <span className="spacer" />
      <button type="button" disabled={busy} onClick={() => void inspect(true)}>按同名匹配</button>
      <button type="button" disabled={busy || !targets.length} onClick={() =>
        map(mappings.map((m, i) => ({ ...m, target: targets[i]?.name ?? '' })))}>按顺序匹配</button>
    </div>
    <div className="sql-mappings">
      <div className="sql-row sql-titles"><span>查询结果字段</span><span /><span>目标字段</span></div>
      {mappings.map((pair, i) => {
        // 查询可能产生重名列，展示类型必须与查询结果位置一致。
        const column = current?.columns[i]
        const missing = !!pair.target && !targetNames.has(pair.target)
        return <div className="sql-row" key={i}>
          <span className="sql-result"><code>{pair.source}</code>{column && <small>{column.type}</small>}</span>
          <ArrowRight size={15} />
          <select aria-label={pair.source + ' 对应的目标字段'} disabled={busy || !targets.length} value={pair.target}
            className={!pair.target || missing ? 'sql-unmatched' : ''} onChange={e => change(i, e.target.value)}>
            <option value="">未匹配</option>
            {missing && <option value={pair.target} disabled>{pair.target}（{targets.length ? '字段不存在' : '待核对'}）</option>}
            {targets.map(c => <option key={c.name} value={c.name}>{c.name} · {c.type}{c.primaryKey ? ' · PK' : ''}</option>)}
          </select>
        </div>
      })}
    </div>
  </>
}
