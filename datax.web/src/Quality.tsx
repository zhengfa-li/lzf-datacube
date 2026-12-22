import { useState } from 'react'
import { createPortal } from 'react-dom'
import { ClipboardCheck, LoaderCircle, Plus, RefreshCw } from 'lucide-react'
import { reason, request, tablePath, taskSources, useQuery, type Column, type Run, type Task } from './api'
import { ErrorBox, Field, Grid, Loading, Modal } from './ui'
import { date, findName, useWorkspace } from './workspace'
import { businessYesterday, dayCount, integerType, timeType } from './taskSchedule'
import { runWindow } from './versionFields'
import {
  amountColumn, canRecheck, changeMetric, comparisons, differences, initialRule, metrics, reconciles, rulePayload, scope, thresholdError,
  windowTarget, type Metric, type RuleInput,
} from './qualityRules'
import './Quality.css'

interface Rule extends RuleInput { id: number }
interface Result extends Omit<RuleInput, 'enabled'> {
  id: number
  ruleId: number
  runId?: number | null
  recheckOfRunId?: number | null
  sourceId?: number | null
  sourceValue?: string | null
  businessDate?: string | null
  sourceWindowColumn?: string | null
  windowColumn?: string | null
  lowerBound?: string | null
  upperBound?: string | null
  addedTime: string
  targetId: number
  targetTable: string
  status: 'PASSED' | 'FAILED' | 'ERROR'
  actualValue?: string | null
  message: string
}
interface Overview { rules: Rule[], results: Result[] }
interface Review { passed: boolean, results: Result[] }
type Props = { task: Task, close: () => void }
const states = { PASSED: '通过', FAILED: '未通过', ERROR: '检测异常' }
const condition = (rule: Rule | Result) => reconciles(rule.comparison)
  ? differences[rule.comparison] + ' ' + rule.threshold + (rule.comparison === 'DP' ? '%' : '')
  : comparisons[rule.comparison] + ' ' + rule.threshold
const measurement = (column?: string) => column ? '合计 ' + column : '行数'

function RuleLabel({ rule }: { rule: Rule | Result }) {
  const id = 'ruleId' in rule ? rule.ruleId : rule.id
  return reconciles(rule.comparison) ? <>
    #{id} 对账 · {rule.sourceTable} {measurement(rule.sourceColumn)}
    <small className="sub">→ 目标{measurement(rule.columnName)}</small>
  </> : <>#{id} {metrics[rule.metric]} {rule.columnName}</>
}

function History({ rows }: { rows: Result[] }) {
  const { sources } = useWorkspace()
  return <Grid headers={['检测时间 / 来源', '目标表', '规则', '通过条件', '实际值', '结果']}
    empty={!rows.length && <p className="quality-empty">暂无记录。启用规则后可手动检测，也可等待下次同步成功。</p>}>
    {rows.map(row => <tr key={row.id}>
      <td>{date(row.addedTime)}<small className="sub">{row.recheckOfRunId ? '复检实例 #' + row.recheckOfRunId
        : row.runId ? '实例 #' + row.runId : '手动检测'}</small></td>
      <td>{row.targetTable}<small className="sub">{row.sourceId && findName(sources, row.sourceId) + ' → '}
        {findName(sources, row.targetId)}</small></td>
      <td><RuleLabel rule={row} />
        <small className="sub">{row.strongRule ? '强规则' : '弱规则'} · {row.windowed
          ? (row.sourceWindowColumn || '—') + ' → ' + (row.windowColumn || '—') : row.dateColumn
            ? (row.sourceDateColumn ? row.sourceDateColumn + ' → ' : '') + row.dateColumn + ' ' + (row.businessDate || '缺少日期') : '全表'}</small>
        {row.windowed && <small className="sub">{runWindow(row) || '缺少实例增量窗口'}</small>}</td>
      <td>{condition(row)}</td><td>{reconciles(row.comparison) ? <>
        来源 {row.sourceValue ?? '—'}<br />目标 {row.actualValue ?? '—'}
        {row.status !== 'ERROR' && <small className="sub">{row.message}</small>}
      </> : row.actualValue ?? '—'}</td>
      <td><span className={'badge dot ' + (row.status === 'PASSED' ? 'SUCCEEDED' : 'FAILED')}>{states[row.status]}</span>
        {row.status === 'ERROR' && <small className="sub quality-error">{row.message}</small>}</td>
    </tr>)}
  </Grid>
}

export function RecheckButton({ run, reload }: { run: Run, reload?: () => void }) {
  const { refresh } = useWorkspace()
  const [open, setOpen] = useState(false)
  const [review, setReview] = useState<Review>()
  function close() {
    setOpen(false)
    setReview(undefined)
    refresh()
    reload?.()
  }
  async function submit() {
    setReview(await request<Review>('/runs/' + run.id + '/recheck', 'POST'))
  }
  const window = runWindow(run)
  return <>
    {canRecheck(run) && <button type="button" className="link" onClick={() => setOpen(true)}>复检强规则</button>}
    {open && createPortal(<Modal title={'复检强规则 · 实例 #' + run.id} size={review ? 'wide' : 'small'}
      onClose={close} submit={review ? undefined : submit} label="确认复检">
      <p>{run.taskName} · 业务日期 {run.businessDate}{window && ' · ' + window}</p>
      {review ? <>
        <p className={review.passed ? 'note' : 'alert'} role="status">
          {review.passed ? '原强规则全部通过。' : '复检未通过，请核对以下检测结果。'}本次结果已单独保存。
        </p>
        <History rows={review.results} />
      </> : <p className="confirm-copy">将按原实例的强规则、业务日期和检测范围重新读取当前数据。保留原检测记录，不重复同步，不推进位点。</p>}
    </Modal>, document.body)}
  </>
}

function MeasureSelect({ fields, value, change, disabled }: {
  fields: Column[], value?: string, change: (name: string) => void, disabled?: boolean
}) {
  const available = fields.filter(c => amountColumn(c.type))
  return <select disabled={disabled} value={value || ''} onChange={e => change(e.target.value)}>
    <option value="">行数</option>
    {value && !available.some(c => c.name === value) && <option disabled value={value}>{value} · 不可用</option>}
    {available.map(c => <option key={c.name} value={c.name}>合计 · {c.name}</option>)}
  </select>
}

const named = (column: Column) => /^[A-Za-z0-9_]{1,64}$/.test(column.name)

function Editor({ task, rule, close, saved }: Props & { rule?: Rule, saved: () => void }) {
  const [form, setForm] = useState<RuleInput>(rule || initialRule('ROW_COUNT'))
  const compare = reconciles(form.comparison)
  const tables = taskSources(task)
  const sourceTable = compare && tables.includes(form.sourceTable || '') ? form.sourceTable || '' : ''
  const source = useQuery<Column[]>(tablePath(task.sourceId, sourceTable))
  const sourceFields = (source.data || []).filter(named)
  const sourceDates = sourceFields.filter(c => timeType(c.type))
  const sourceReady = !!source.data && !source.error && !source.loading
    && (!form.sourceColumn || sourceFields.some(c => c.name === form.sourceColumn && amountColumn(c.type)))
    && (!form.dateColumn || sourceDates.some(c => c.name === form.sourceDateColumn))
  const needsField = form.metric !== 'ROW_COUNT'
  const columns = useQuery<Column[]>(tablePath(task.targetId, task.targetTable))
  const fields = (columns.data || []).filter(named)
  const available = fields.filter(column => form.metric !== 'SUM' || amountColumn(column.type))
  const dates = fields.filter(column => timeType(column.type))
  const dateMissing = !!form.dateColumn && !dates.some(c => c.name === form.dateColumn)
  const target = windowTarget(task)
  const positionType = task.syncMode === 'TIME' ? timeType : integerType
  const sourceType = sourceFields.find(c => c.name === task.watermarkColumn)?.type || ''
  const targetType = fields.find(c => c.name === target)?.type || ''
  const losesTime = targetType.toLowerCase() === 'date' && sourceType.toLowerCase() !== 'date'
  const windowReady = !!target && sourceTable === task.sourceTable && !losesTime
    && positionType(targetType) && positionType(sourceType)
  const invalid = thresholdError(form.metric, form.threshold, form.comparison, form.sourceColumn)
  const ready = !invalid && !dateMissing && !columns.loading && !columns.error && (!form.windowed || windowReady)
    && (!needsField || available.some(c => c.name === form.columnName)) && (!compare || sourceReady)
  function changeMode(reconcile: boolean) {
    const base = changeMetric(form, 'ROW_COUNT')
    setForm(reconcile ? { ...base, comparison: 'DA', threshold: '0', sourceColumn: '', sourceDateColumn: '',
      sourceTable: tables.length === 1 ? tables[0] : '' } : base)
  }
  async function submit() {
    if (!ready) return
    await request('/tasks/' + task.id + '/quality/rules' + (rule ? '/' + rule.id : ''), rule ? 'PUT' : 'POST',
      rulePayload(form))
    saved()
  }
  return <Modal title={rule ? '编辑质量规则 #' + rule.id : '新增质量规则'} onClose={close}
    submit={submit} label="保存规则" disabled={!ready}>
    <div className="quality-editor">
      <p>目标表 <strong>{task.targetTable}</strong></p>
      <div className="form-grid">
        <Field title="检测方式">
          <select value={compare ? 'compare' : 'target'} onChange={e => changeMode(e.target.value === 'compare')}>
            <option value="target">目标表检测</option>
            <option value="compare">源端与目标端对账</option>
          </select>
        </Field>
        <Field title="规则强度">
          <select value={form.strongRule ? 'strong' : 'weak'}
            onChange={e => setForm({ ...form, strongRule: e.target.value === 'strong' })}>
            <option value="weak">弱规则 · 仅告警</option>
            <option value="strong">强规则 · 告警并阻止下游</option>
          </select>
        </Field>
      </div>
      {compare && <>
        <Field title="对账来源表" required hint="按两端物理表统计有效行。全表和按业务日对账不套用任务 SQL 或位点条件。">
          <select required value={sourceTable} onChange={e =>
            setForm({ ...form, sourceTable: e.target.value, sourceColumn: '', sourceDateColumn: '' })}>
            <option disabled value="">{form.sourceTable && !sourceTable ? form.sourceTable + ' · 不可用' : '请选择任务来源表'}</option>
            {tables.map(table => <option key={table} value={table}>{table}</option>)}
          </select>
        </Field>
        <ErrorBox message={source.error} retry={source.reload} />
        <div className="form-grid">
          <Field title="来源指标">
            <MeasureSelect disabled={!source.data} fields={sourceFields} value={form.sourceColumn}
              change={sourceColumn => setForm({ ...form, sourceColumn })} />
          </Field>
          <Field title="目标指标">
            <MeasureSelect fields={fields} value={form.columnName} change={columnName =>
              setForm({ ...form, columnName, metric: columnName ? 'SUM' : 'ROW_COUNT' })} />
          </Field>
        </div>
      </>}
      <div className="form-grid">
        <Field title={compare ? '目标检测范围' : '检测范围'} wide={!compare} hint={form.windowed
          ? task.syncMode === 'TIME' ? '包含起点，不含截止时间。' : '不含起点，包含截止位点。'
          : form.dateColumn ? '按目标表该字段筛选实例业务日。' :
          !dates.length && columns.data ? '目标表没有可用的日期字段。' : undefined}>
          <select disabled={columns.loading} value={form.windowed ? '$window' : form.dateColumn}
            onChange={e => {
              const windowed = e.target.value === '$window'
              const dateColumn = windowed ? '' : e.target.value
              setForm({ ...form, windowed, dateColumn, sourceDateColumn: dateColumn ? form.sourceDateColumn : '' })
            }}>
            <option value="">全表有效行</option>
            {compare && (target || form.windowed) && <option value="$window" disabled={!windowReady}>
              实例增量窗口 · {windowReady ? target : losesTime && sourceType ? '目标 DATE 会丢失时间' : '不可用'}
            </option>}
            {dateMissing && <option disabled value={form.dateColumn}>{form.dateColumn} · {columns.loading ? '加载中…' : '不可用'}</option>}
            {dates.map(c => <option value={c.name} key={c.name}>按业务日 · {c.name}</option>)}
          </select>
        </Field>
        {compare && <Field title="来源检测范围" required={!!form.dateColumn}>
          <select disabled={!form.dateColumn || !source.data} required={!!form.dateColumn} value={form.sourceDateColumn || ''}
            onChange={e => setForm({ ...form, sourceDateColumn: e.target.value })}>
            <option value="" disabled>{form.windowed ? '实例增量窗口 · ' + (task.watermarkColumn || '不可用')
              : !form.dateColumn ? '全表有效行' : source.data && !sourceDates.length
              ? '没有日期字段' : '请选择来源日期字段'}</option>
            {sourceDates.map(c => <option value={c.name} key={c.name}>按业务日 · {c.name}</option>)}
          </select>
        </Field>}
      </div>
      {form.windowed && !windowReady && !source.loading && !columns.loading &&
        <ErrorBox message="位点字段不可用，请检查任务的位点映射和两端字段类型。" />}
      <ErrorBox message={columns.error} retry={columns.reload} />
      {!compare && <Field title="检测指标" hint={scope[form.metric]}>
        <select value={form.metric} onChange={e => setForm(changeMetric(form, e.target.value as Metric))}>
          {Object.entries(metrics).map(([key, label]) => <option key={key} value={key}>{label}</option>)}
        </select>
      </Field>}
      {!compare && needsField &&
        <Field title="目标字段" required>
          <select required value={form.columnName} disabled={columns.loading}
            onChange={e => setForm({ ...form, columnName: e.target.value })}>
            <option value="" disabled>{columns.loading ? '加载中…' : available.length ? '请选择字段'
              : form.metric === 'SUM' ? '没有数值字段' : '没有可用字段'}</option>
            {available.map(c => <option value={c.name} key={c.name}>{c.name} · {c.type}</option>)}
          </select>
        </Field>
      }
      <div className="form-grid">
        <Field title="通过条件" hint={form.comparison === 'DP' ? '绝对差值除以来源绝对值。来源为 0 时目标须为 0。' : undefined}>
          <select value={form.comparison} onChange={e => setForm({ ...form, comparison: e.target.value as RuleInput['comparison'] })}>
            {Object.entries(compare ? differences : comparisons).map(([key, label]) =>
              <option value={key} key={key}>{compare ? '' : '实际值 '}{label} 阈值</option>)}
          </select>
        </Field>
        <Field title={form.comparison === 'DP' ? '阈值（%）' : '阈值'} required>
          <input required maxLength={64} value={form.threshold} inputMode={form.metric === 'SUM' || compare ? 'decimal' : 'numeric'}
            aria-invalid={!!invalid} onChange={e => setForm({ ...form, threshold: e.target.value })} />
        </Field>
      </div>
      <ErrorBox message={invalid} />
      <label className="check"><input type="checkbox" checked={form.enabled}
        onChange={e => setForm({ ...form, enabled: e.target.checked })} />{form.windowed
          ? '启用规则，按同步实例窗口自动对账。复检沿用原窗口，手动检测跳过此规则。'
          : '启用规则，参与手动检测和同步成功后的自动检测'}</label>
    </div>
  </Modal>
}

function QualityDialog({ task, close }: Props) {
  const { sources } = useWorkspace()
  const path = '/tasks/' + task.id + '/quality'
  const overview = useQuery<Overview>(path)
  const [editing, edit] = useState<Rule | 'new'>()
  const [history, showHistory] = useState(false)
  const [businessDate, setBusinessDate] = useState(() => businessYesterday())
  const [deleting, remove] = useState<number>()
  const [operation, setOperation] = useState('')
  const [message, setMessage] = useState('')
  const [error, setError] = useState('')
  const rules = overview.data?.rules || []
  const enabled = rules.filter(rule => rule.enabled).length
  const windows = rules.filter(rule => rule.enabled && rule.windowed).length
  const target = windowTarget(task)
  const daily = rules.some(rule => rule.enabled && rule.dateColumn)
  const invalidDay = daily && (!dayCount(businessDate, businessDate) || businessDate > '9998-12-31')

  async function run(action: 'check' | 'delete' | 'toggle', rule?: Rule) {
    if (operation) return
    setError('')
    setMessage('')
    setOperation(action)
    try {
      if (action === 'check') {
        const query = daily ? '?businessDate=' + encodeURIComponent(businessDate) : ''
        const rows = await request<Result[]>(path + '/check' + query, 'POST')
        const failed = rows.filter(row => row.status !== 'PASSED').length
        setMessage('本次检测 ' + rows.length + ' 条，' + (failed ? failed + ' 条未通过或异常' : '全部通过'))
        showHistory(true)
      } else if (rule) {
        await request(path + '/rules/' + rule.id, action === 'delete' ? 'DELETE' : 'PUT',
          action === 'delete' ? undefined : rulePayload(rule, !rule.enabled))
      }
      remove(undefined)
      overview.reload()
    } catch (err) {
      setError(reason(err))
    } finally {
      setOperation('')
    }
  }

  if (editing) return <Editor task={task} rule={editing === 'new' ? undefined : editing} close={() => edit(undefined)}
    saved={() => { edit(undefined); setError(''); remove(undefined); overview.reload() }} />

  return <Modal title={'数据质量 · ' + task.name} size="wide" onClose={() => { if (!operation) close() }}>
    <div className="quality-panel">
      <div className="quality-scope">
        <strong>{findName(sources, task.targetId)} · {task.targetTable}</strong>
        <span>同步成功后可检测目标表或执行源端与目标端对账。按日规则使用实例业务日期，手动检测只记录结果。</span>
        {windows > 0 && <span>手动检测跳过 {windows} 条增量窗口对账规则。复检沿用原实例的上下界。</span>}
        <span>检测异常或未通过时发送站内告警。强规则还会阻止工作流下游执行或暂停单任务后续日期的补数据。已写入的数据和位点保持不变。</span>
      </div>
      <fieldset disabled={!!operation}>
        <div className="tabs">
          <button type="button" className={history ? '' : 'active'} onClick={() => showHistory(false)}>检测规则 ({rules.length})</button>
          <button type="button" className={history ? 'active' : ''} onClick={() => { showHistory(true); remove(undefined) }}>检测记录</button>
          <span className="spacer" />
          <button type="button" className="icon" aria-label="刷新质量数据" onClick={() => { setMessage(''); overview.reload() }}>
            <RefreshCw className={overview.busy ? 'spin' : ''} size={15} />
          </button>
        </div>
        <ErrorBox message={overview.error} retry={overview.reload} />
        <ErrorBox message={error} />
        {overview.loading ? <Loading /> : overview.data && <>
          <div className="quality-toolbar">
            <small role="status">{history ? message || '显示最近 100 条检测结果' : '已启用 ' + enabled + ' 条'}</small>
            <span className="spacer" />
            {daily && <label className="quality-day">手动检测业务日期
              <input type="date" min="1000-01-01" max="9998-12-31" value={businessDate} aria-invalid={invalidDay}
                onChange={e => setBusinessDate(e.target.value)} />
            </label>}
            <button type="button" disabled={enabled === windows || overview.busy || invalidDay} onClick={() => void run('check')}>
              {operation === 'check' ? <><LoaderCircle size={14} className="spin" />检测中…</> : '立即检测'}
            </button>
            {!history && <button type="button" className="primary" onClick={() => { remove(undefined); edit('new') }}>
              <Plus size={14} />新增规则</button>}
          </div>
          {history ? <History rows={overview.data.results} /> :
            <Grid headers={['指标 / 字段', '检测范围', '通过条件', '状态', '操作']}
              empty={!rules.length && <p className="quality-empty">暂无规则。可设置行数、空值、重复值、金额合计或两端对账。</p>}>
              {rules.map(rule => <tr key={rule.id}>
                <td><RuleLabel rule={rule} />
                  <small className="sub">{rule.strongRule ? '强规则' : '弱规则'}</small></td>
                <td>{rule.windowed ? '实例增量窗口' : rule.dateColumn ? '按业务日' : '全表'}
                  {rule.windowed && <small className="sub">{target && rule.sourceTable === task.sourceTable
                    ? task.watermarkColumn + ' → ' + target : '位点映射不可用'}</small>}
                  {rule.dateColumn && <small className="sub">{rule.sourceDateColumn && rule.sourceDateColumn + ' → '}{rule.dateColumn}</small>}</td>
                <td>{condition(rule)}</td>
                <td><span className={'badge dot ' + (rule.enabled ? 'SUCCEEDED' : '')}>{rule.enabled ? '已启用' : '已停用'}</span></td>
                <td><div className="actions">
                  {deleting === rule.id ? <>
                    <span>保留历史记录，确认删除？</span>
                    <button type="button" className="link" onClick={() => remove(undefined)}>取消</button>
                    <button type="button" className="link danger" onClick={() => void run('delete', rule)}>确认删除</button>
                  </> : <>
                    <button type="button" className="link" onClick={() => edit(rule)}>编辑</button>
                    <button type="button" className="link" onClick={() => void run('toggle', rule)}>{rule.enabled ? '停用' : '启用'}</button>
                    <button type="button" className="link danger" onClick={() => remove(rule.id)}>删除</button>
                  </>}
                </div></td>
              </tr>)}
            </Grid>}
        </>}
      </fieldset>
    </div>
  </Modal>
}

export function QualityButton({ task }: { task: Task }) {
  const [open, setOpen] = useState(false)
  return <>
    <button className="link" type="button" onClick={() => setOpen(true)}><ClipboardCheck size={14} />数据质量</button>
    {open && createPortal(<QualityDialog task={task} close={() => setOpen(false)} />, document.body)}
  </>
}
