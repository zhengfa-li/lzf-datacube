import { useEffect, useId, useRef, useState } from 'react'
import { ArrowRight, Braces, CircleStop, Clock, CodeXml, Columns2, Copy, Database, Ellipsis, Play, Plus, TriangleAlert, X } from 'lucide-react'
import { checkingQuality, dbLabel, occupied, request, running, tablePath, tables, taskSources, useQuery, type Column, type Mapping, type Run, type Task } from './api'
import { count, date, estimatedWrites, findName, matches, useWorkspace, type Panel } from './workspace'
import { Delete, Empty, ErrorBox, Field, Grid, Loading, Modal, SearchBox, SourceSelect, Status, TableSelect, statusLabel } from './ui'
import { SqlEditor, SqlSource, SqlWarnings, useSqlMapping } from './sql'
import { sqlIssueSummary } from './sqlIssues'
import { mappingIssues, sameName, validWatermark } from './taskMapping'
import { changedRange, watermarkUpdate, type CursorChoice } from './watermark'
import { WatermarkChoice } from './WatermarkChoice'
import { businessYesterday, canBackfill, copyName, integerType, retrySummary, singleIntegerKey, timeType, timeValue, validTime } from './taskSchedule'
import { CronFields } from './CronFields'
import { useTaskSchedules } from './TaskSchedules'
import { BackfillButton, RunInfo } from './Schedule'
import { SchemaButton } from './batchSchema'
import { QualityButton, RecheckButton } from './Quality'
import { qualityLabel } from './qualityRules'
import { VersionButton } from './Versions'
import { BatchButton } from './batch'
import { HistoryDate, HistoryPager, HistorySearch, useHistory } from './History'
import type { HistoryPage } from './historyModel'

interface EndpointProps {
  title: string
  source: number
  table: string
  onChange: (source: number, table: string) => void
}
function Endpoint({ title, source, table, onChange }: EndpointProps) {
  const { assets, layers, sources } = useWorkspace()
  const current = sources.find(s => s.id === source)
  const list = useQuery<string[]>(tables(source))
  const asset = assets.find(a => a.sourceId === source && a.tableName === table)
  const layer = layers.find(l => l.id === asset?.layerId)
  return <div className="endpoint">
    <div className="db-ident"><Database size={15} />{title}{current && ' · ' + dbLabel(current)}
      {layer && <span className="badge blue">{layer.code} · {asset?.name}</span>}</div>
    <Field title="数据源" required><SourceSelect value={source} set={id => onChange(id, '')} /></Field>
    <Field title="数据表" required><TableSelect value={table} set={t => onChange(source, t)}
      disabled={!source} tables={list.data} loading={list.loading} /></Field>
    <ErrorBox message={list.error} retry={list.reload} />
    {list.data && table && !list.data.includes(table) && <ErrorBox message={'找不到原表 ' + table + '，请重新选择'} />}
  </div>
}

function ColumnSelect({ columns, value, change, side }:
  { columns: Column[], value: string, change: (name: string) => void, side: string }) {
  return <select required aria-label={side} value={value} onChange={e => change(e.target.value)}>
    <option value="" disabled>选择{side}</option>
    {value && !columns.some(c => c.name === value) && <option value={value} disabled>{value}（字段已移除）</option>}
    {columns.map(c => <option key={c.name} value={c.name}>{c.name} · {c.type}{c.primaryKey ? ' · PK' : ''}</option>)}
  </select>
}
function Mappings({ left, right, value, change }:
  { left: Column[], right: Column[], value: Mapping[], change: (rows: Mapping[]) => void }) {
  const issues = mappingIssues(left, right, value)
  function modify(index: number, values: Partial<Mapping>) {
    change(value.map((v, i) => i === index ? { ...v, ...values } : v))
  }
  return <>
    <div className="toolbar plain"><h3>字段映射</h3><span className="muted">{value.length} 对</span><span className="spacer" />
      <button type="button" onClick={() => change(sameName(left, right))}>按同名匹配</button>
      <button type="button" onClick={() => change(left.slice(0, right.length)
        .map((c, i) => ({ source: c.name, target: right[i]?.name ?? '' })))}>按顺序匹配</button>
    </div>
    <SqlWarnings result={{ warnings: [], issues }} />
    <div className="mapping">
      {value.map((v, i) => <div className="map-row" key={i}>
        <ColumnSelect columns={left} side="源字段" value={v.source} change={source => modify(i, { source })} />
        <ArrowRight size={16} />
        <ColumnSelect columns={right} side="目标字段" value={v.target} change={target => modify(i, { target })} />
        <button className="icon danger" type="button" aria-label="移除映射" onClick={() => change(value.filter((_, row) => i !== row))}><X size={16} /></button>
      </div>)}
    </div>
    <button type="button" className="link" onClick={() => change([...value, { source: '', target: '' }])}><Plus size={15} />添加映射</button>
  </>
}

function postgresUpdateError(columns: Column[], mappings: Mapping[]) {
  const keys = columns.filter(c => c.primaryKey)
  if (!keys.length) return 'PostgreSQL 目标表没有主键，请选择追加写入。'
  const assigned = new Set(mappings.map(m => m.target))
  const missing = keys.filter(c => !assigned.has(c.name)).map(c => c.name)
  if (missing.length) return '请映射目标主键字段 ' + missing.join('、')
  if (!columns.some(c => !c.primaryKey && assigned.has(c.name))) return '请映射至少一个非主键字段。'
  return ''
}

export function TaskEditor({ panel }: { panel: Extract<Panel, { kind: 'tasks' }> }) {
  const { sources, tasks, projectId, show, refresh, notify } = useWorkspace()
  const { item, copy, asset } = panel
  const template = item ?? copy
  const [receipt, setReceipt] = useState<Task>()
  const [mappingMode, setMappingMode] = useState<Task['mappingMode']>(template?.mappingMode ?? 'FIELD')
  const sql = mappingMode === 'SQL'
  const [name, setName] = useState(() => copy ? copyName(copy.name, tasks) : item?.name ?? '')
  const [description, setDescription] = useState(template?.description ?? '')
  const targetAsset = 'asTarget' in panel && panel.asTarget === true ? asset : undefined
  const readerAsset = targetAsset ? undefined : asset
  const [sourceId, setSource] = useState(template?.sourceId ?? readerAsset?.sourceId ?? 0)
  const [sourceTable, setSourceTable] = useState(template?.mappingMode === 'SQL' ? '' : template?.sourceTable ?? readerAsset?.tableName ?? '')
  const [browseTable, browse] = useState((template && taskSources(template)[0]) || readerAsset?.tableName || '')
  const [targetId, setTarget] = useState(template?.targetId ?? targetAsset?.sourceId ?? 0)
  const [targetTable, setTargetTable] = useState(template?.targetTable ?? targetAsset?.tableName ?? '')
  const [syncMode, setSyncMode] = useState<Task['syncMode']>(template?.syncMode ?? 'FULL')
  const [writeMode, setWriteMode] = useState<Task['writeMode']>(template?.writeMode ?? 'update')
  const [watermarkColumn, setColumn] = useState(template?.watermarkColumn ?? '')
  const [editedStart, setWatermark] = useState<string>()
  const [choice, choose] = useState<CursorChoice>()
  const [channel, setChannel] = useState(template?.channel ?? 1)
  const [splitPk, setSplitPk] = useState(template?.splitPk ?? '')
  const [timeoutSeconds, setTimeoutSeconds] = useState(template?.timeoutSeconds ?? 3600)
  const [retryCount, setRetryCount] = useState(template?.retryCount ?? 0)
  const [retryIntervalSeconds, setRetryInterval] = useState(template?.retryIntervalSeconds ?? 60)
  const [delayMinutes, setDelayMinutes] = useState(template?.delayMinutes ?? 0)
  const [lookbackMinutes, setLookbackMinutes] = useState(template?.lookbackMinutes ?? 0)
  const [cron, setCron] = useState(item?.cron ?? '')
  const [enabled, enable] = useState(item?.enabled ?? !copy)
  const [pairs, setPairs] = useState<Mapping[] | undefined>(template?.mappingMode === 'SQL' ? undefined : template?.mappings)
  const sqlModel = useSqlMapping(sql, template, { projectId, sourceId, targetId, targetTable, writeMode })
  const left = useQuery<Column[]>(sql ? '' : tablePath(sourceId, sourceTable))
  const right = useQuery<Column[]>(tablePath(targetId, targetTable))
  const columns = left.data || []
  const source = sources.find(s => s.id === sourceId)
  const target = sources.find(s => s.id === targetId)
  const splitKey = singleIntegerKey(columns, source?.dbType === 'POSTGRESQL')
  const targets = right.data || []
  const validTables = columns.length > 0 && targets.length > 0
  const mappings = sql ? sqlModel.mappings : pairs ?? sameName(columns, targets)
  const postgres = target?.dbType === 'POSTGRESQL'
  const upsertError = !sql && postgres && writeMode === 'update' && validTables ? postgresUpdateError(targets, mappings) : ''
  const writeHint = writeMode === 'insert' ? '直接插入，重复键可能导致失败。' : postgres
    ? '按主键更新。必须映射全部目标主键和至少一个非主键字段。'
    : '主键或唯一键冲突时更新，其余插入。'
  const timed = !sql && syncMode === 'TIME'
  const incremental = !sql && syncMode !== 'FULL'
  const watermarkColumns = columns.filter(c => timed ? timeType(c.type) : integerType(c.type))
  const dateOnly = timed && watermarkColumns.some(c => c.name === watermarkColumn && /^date$/i.test(c.type))
  const range = { sourceId, sourceTable, targetId, targetTable, syncMode, watermarkColumn }
  const review = item && incremental && watermarkColumn && changedRange(item, range)
  const watermark = editedStart ?? (copy ? '' : item?.syncMode === syncMode ? item.watermark : timed ? businessYesterday() + ' 00:00:00' : '0')
  const update = incremental ? watermarkUpdate(item, editedStart, review ? choice : undefined) : {}
  const keys = targets.filter(c => c.primaryKey)
  const needsKey = !keys.length || keys.some(c => !mappings.some(m => m.target === c.name))
  const retryDisabled = writeMode !== 'update' || (!!targets.length && needsKey)
  function changeMode(mode: Task['syncMode']) {
    choose(undefined)
    setSyncMode(mode)
    if (mode === 'TIME') setWriteMode('update')
    setColumn(mode === template?.syncMode ? template.watermarkColumn : '')
    setWatermark(undefined)
  }
  function changeSource(id: number, table: string) {
    choose(undefined)
    setSource(id)
    setSourceTable(table)
    setSplitPk('')
    browse(table)
    setColumn('')
    setWatermark(undefined)
    setPairs(undefined)
  }
  async function submit() {
    if (!name.trim()) throw new Error('请填写任务名称')
    if (!sql) {
      const sameDatabase = sourceId === targetId || (source?.endpointKey && source.endpointKey === target?.endpointKey)
      if (sameDatabase && (postgres ? sourceTable === targetTable : sourceTable.toLowerCase() === targetTable.toLowerCase())) {
        throw new Error('来源表与目标表不能相同')
      }
      if (!mappings.length) throw new Error('请添加至少一对字段映射')
      if (splitPk && splitPk !== splitKey) throw new Error('分片键已失效，请重新选择或关闭分片')
      if (upsertError) throw new Error(upsertError)
      if (new Set(mappings.map(m => m.target)).size !== mappings.length) throw new Error('同一目标字段只能映射一次')
      if (mappings.some(m => !columns.some(c => c.name === m.source) || !targets.some(c => c.name === m.target))) {
        throw new Error('字段已变更，请重新配置映射')
      }
    }
    if (incremental && !watermarkColumns.some(c => c.name === watermarkColumn)) {
      throw new Error(timed ? '请选择来源表中的日期或日期时间字段' : '请选择来源表中有效的递增整数字段')
    }
    if (review && !choice) throw new Error('请先确认增量位点的处理方式')
    const start = review && choice ? choice.watermark.trim() : watermark.trim()
    if (timed && !validTime(start, dateOnly)) throw new Error('请填写有效的时间起点，日期字段从当天零点开始')
    if (incremental && !timed && !validWatermark(start)) throw new Error('增量起点需为 1 至 20 位整数，可带负号')
    if (timed && writeMode !== 'update') throw new Error('时间增量要求使用插入或更新')
    if (retryCount > 0 && (writeMode !== 'update' || (!sql && retryDisabled))) throw new Error('自动重试需使用插入或更新并映射所有目标主键，请检查映射或将重试次数改为 0')
    if (cron.trim() && cron.trim().split(/\s+/).length !== 6) throw new Error('请输入六段式 Spring Cron 表达式')
    const saved = await request<Task>(item ? '/tasks/' + item.id : '/tasks', item ? 'PUT' : 'POST', {
      projectId, configVersion: item?.configVersion, name: name.trim(), sourceId,
      sourceTable: sql ? '' : sourceTable, targetId, targetTable,
      mappingMode, querySql: sql ? sqlModel.query.trim() : '', syncMode: sql ? 'FULL' : syncMode, writeMode,
      watermarkColumn: incremental ? watermarkColumn : '', watermark: incremental ? start : '0',
      ...update,
      retryCount, retryIntervalSeconds: retryCount ? retryIntervalSeconds : 60,
      delayMinutes: timed && !dateOnly ? delayMinutes : 0,
      lookbackMinutes: timed && !dateOnly ? lookbackMinutes : 0,
      channel, splitPk: sql ? '' : splitPk,
      timeoutSeconds, cron: cron.trim(), enabled: !!cron.trim() && enabled, mappings, description: description.trim(),
    })
    refresh()
    if (saved?.warnings?.length) {
      setReceipt(saved)
    } else {
      show(null)
      notify(item ? '修改已保存' : '创建成功')
    }
  }
  if (receipt) return <Modal key="saved" title="同步任务已保存">
    <p className="confirm-copy">「{receipt.name}」已保存至同步任务列表。</p>
    <SqlWarnings result={receipt} saved />
  </Modal>
  return <Modal size="wide" title={item ? '编辑同步任务' : copy ? '复制同步任务' : '新建同步任务'} submit={submit}
    actions={item && <VersionButton task={item} baseline={item.configVersion} />}
    disabled={sql ? !sqlModel.ready || sqlModel.busy : !validTables}>
    {copy && <p className="note">复制自「{copy.name}」，调度默认关闭。请核对目标表。质量规则、运行记录和工作流关系不会复制。
      {incremental && '请重新填写增量起点，副本不会沿用原位点。'}</p>}
    <div className="task-basics">
      <Field title="任务名称" required><input required value={name} onChange={e => setName(e.target.value)} maxLength={80} placeholder="输入同步任务名称" /></Field>
      <div className="field"><span>映射方式</span>
        <div className="mapping-mode" role="group" aria-label="映射方式">
          <button type="button" aria-pressed={!sql} onClick={() => {
            if (syncMode === 'TIME') setWriteMode('update')
            setMappingMode('FIELD')
          }}><Columns2 size={15} />字段映射</button>
          <button type="button" aria-pressed={sql} onClick={() => setMappingMode('SQL')}><CodeXml size={16} />SQL 映射</button>
        </div>
      </div>
    </div>
    {!sources.length && <p className="note">请先在「数据源」中添加 MySQL 或 PostgreSQL 连接。</p>}
    <div className="endpoints">
      {sql ? <SqlSource sourceId={sourceId} table={browseTable} change={id => changeSource(id, '')} browse={browse} /> :
        <Endpoint title="来源" source={sourceId} table={sourceTable} onChange={changeSource} />}
      <ArrowRight size={20} />
      <Endpoint title="目标" source={targetId} table={targetTable} onChange={(id, table) => {
        choose(undefined)
        setTarget(id)
        setTargetTable(table)
        setPairs(undefined)
      }} />
    </div>
    <ErrorBox message={left.error} retry={left.reload} /><ErrorBox message={right.error} retry={right.reload} />
    {sql ? <SqlEditor model={sqlModel} sourceId={sourceId} table={browseTable} targets={targets} /> :
      (left.loading || right.loading) ? <Loading /> : validTables ?
      <Mappings left={columns} right={targets} value={mappings} change={setPairs} /> :
      <p className="note">选择来源表和目标表后，系统将按同名字段匹配，也可手动调整。</p>}
    <h3 className="section-label">同步配置</h3>
    <p className="note">{sql ? '按查询结果写入。' : syncMode === 'FULL' ? '每次读取全部有效记录。'
      : timed ? '按时间窗口读取，迟到数据可通过回看补齐。' : '只读取位点之后的新记录，旧记录的修改不会自动同步。'}
      来源表存在 valid 字段时仅同步有效记录。同步不会清空目标表或删除目标端缺失的记录。
      {writeMode === 'insert' && '重复运行可能重复写入。'}</p>
    <div className="form-grid">
      <Field title="读取方式" hint={sql ? 'SQL 映射按查询结果全量读取。' : undefined}>
        <select disabled={sql} value={sql ? 'FULL' : syncMode} onChange={e => changeMode(e.target.value as Task['syncMode'])}>
        <option value="FULL">全量读取</option><option value="INCREMENTAL">数字增量</option><option value="TIME">时间增量</option></select></Field>
      <Field title="写入方式" hint={timed ? '时间增量固定为插入或更新。' + writeHint : writeHint}>
        <select disabled={timed} value={writeMode} onChange={e => {
          setWriteMode(e.target.value as Task['writeMode'])
          if (e.target.value === 'insert') setRetryCount(0)
        }}>
          <option value="update">{postgres ? '插入或更新（upsert）' : '插入或更新（update）'}</option><option value="insert">追加写入（insert）</option></select></Field>
      {upsertError && <div className="full"><ErrorBox message={upsertError} /></div>}
      {incremental && <>
        <Field title="增量字段" required hint={timed ? '选择日期或日期时间字段。' : '选择单调递增的整型字段'}>
          <ColumnSelect side="增量字段" columns={watermarkColumns} value={watermarkColumn} change={column => {
            choose(undefined)
            setColumn(column)
            if (item && item.syncMode !== 'FULL') setWatermark(undefined)
            else if (timed && watermark && watermarkColumns.some(c => c.name === column && /^date$/i.test(c.type))) {
              setWatermark(watermark.slice(0, 10) + ' 00:00:00')
            }
          }} />
        </Field>
        {item && review ? <WatermarkChoice current={item} next={range} value={choice} change={choose} dateOnly={dateOnly} />
          : timed ? <Field title="时间起点（UTC+8）" required
          hint={dateOnly ? '按整日同步，不含服务端当日。' : '包含回看后的起点，不含截止时间。成功后位点推进到截止时间。'}>
          {dateOnly ? <input required type="date" value={watermark.slice(0, 10)}
            onChange={e => setWatermark(e.target.value ? e.target.value + ' 00:00:00' : '')} /> :
            <input required type="datetime-local" step="1" value={watermark.replace(' ', 'T')}
              onChange={e => setWatermark(timeValue(e.target.value))} />}
        </Field> : <Field title="增量起点" required hint="填写 1 至 20 位整数。读取大于此值的记录，成功后自动推进。">
          <input required value={watermark} onChange={e => setWatermark(e.target.value)} />
        </Field>}
        {!review && 'watermarkAction' in update && <div className="note full">
          保存后将重置当前位点 {item?.watermark}，可能重复写入或跳过数据。请核对起点。
        </div>}
      </>}
      {timed && !dateOnly && <>
        <Field title="延迟（分钟）" hint="从当前时间减去延迟，作为本次截止时间。0 表示不延迟。">
          <input type="number" min={0} step={1} required value={delayMinutes} onChange={e => setDelayMinutes(Number(e.target.value))} />
        </Field>
        <Field title="回看（分钟）" hint="从位点往前重读，按主键更新。首次同步也生效，补数据仍按整日。">
          <input type="number" min={0} step={1} required value={lookbackMinutes} onChange={e => setLookbackMinutes(Number(e.target.value))} />
        </Field>
      </>}
      {!sql && <Field title="主键分片" wide hint={splitKey
        ? '开启后按来源主键范围并行读取，使用 2 至 8 个通道，会增加来源库的连接数。'
        : '仅支持来源表的单列整数主键，列名须可直接引用。PostgreSQL 仅支持小写列名。'}>
        <select disabled={!splitKey && !splitPk} value={splitPk} onChange={e => {
          setSplitPk(e.target.value)
          if (e.target.value && channel < 2) setChannel(2)
        }}>
          <option value="">关闭 · 单路读取</option>
          {splitPk && splitPk !== splitKey && <option value={splitPk} disabled>{splitPk}（分片键已失效）</option>}
          {splitKey && <option value={splitKey}>按 {splitKey} 分片读取</option>}
        </select>
      </Field>}
      <Field title="并发通道数" hint={sql || !splitPk ? '当前单路读取，增加通道数不会拆分查询。' : undefined}>
        <input type="number" required min={!sql && splitPk ? 2 : 1} max={8} value={channel || ''}
          onChange={e => setChannel(Number(e.target.value))} />
      </Field>
      <Field title="超时（秒）"><input type="number" required min={30} max={86400} value={timeoutSeconds || ''} onChange={e => setTimeoutSeconds(Number(e.target.value))} /></Field>
      <Field title="失败重试" hint={retryDisabled ? '开启重试需使用插入或更新，并映射全部目标主键。' : '仅临时故障自动重试，沿用原业务日期和读取窗口，等待时仍占用目标表。'}>
        <select value={retryCount} onChange={e => setRetryCount(Number(e.target.value))}>
          <option value={0}>不重试</option>
          {[1, 2, 3].map(n => <option key={n} value={n} disabled={retryDisabled}>重试 {n} 次</option>)}
        </select>
      </Field>
      <Field title="重试间隔（秒）" hint="可设置 5 至 3,600 秒">
        <input type="number" disabled={!retryCount} required min={5} max={3600} value={retryIntervalSeconds || ''}
          onChange={e => setRetryInterval(Number(e.target.value))} /></Field>
    </div>
    <h3 className="section-label">运行计划</h3>
    <div className="form-grid">
      <CronFields cron={cron} setCron={setCron} enabled={enabled} enable={enable} />
      <Field title="说明" wide><textarea rows={2} value={description} onChange={e => setDescription(e.target.value)} maxLength={500} placeholder="选填" /></Field>
    </div>
  </Modal>
}

const sourceNames = (task: Task) => taskSources(task).join('、') || 'SQL 查询结果'

function useStart() {
  const { show, refresh, sources } = useWorkspace()
  return (task: Task, history?: Run) => show({
    kind: 'confirm', title: '运行同步任务', label: '开始运行',
    message: (history ? '将按当前配置和位点运行，业务日期为 ' + businessYesterday() + '。' : '') +
      (task.warnings?.length ? sqlIssueSummary(task) + '。' : '') +
      '「' + task.name + '」将从 ' + sourceNames(task) + ' ' +
      (task.syncMode === 'FULL' ? '全量读取' : '增量读取') + '，向 ' + task.targetTable +
      (task.writeMode === 'insert' ? ' 追加写入。' : sources.find(s => s.id === task.targetId)?.dbType === 'POSTGRESQL'
        ? ' 写入数据，主键冲突时会更新已有记录。' : ' 写入数据，主键或唯一键冲突时会更新已有记录。'),
    action: async () => {
      const run = await request<Run>('/tasks/' + task.id + '/runs', 'POST')
      refresh()
      show({ kind: 'log', id: run.id })
    },
  })
}

function TaskMenu({ task, locked }: { task: Task, locked: boolean }) {
  const { show, navigate } = useWorkspace()
  const id = useId()
  const menu = useRef<HTMLDivElement>(null)
  return <>
    <button className="icon" type="button" aria-label={'更多操作 · ' + task.name} title="更多操作" popoverTarget={id}
      onClick={e => {
        const rect = e.currentTarget.getBoundingClientRect()
        const box = menu.current
        if (!box) return
        box.style.left = Math.max(6, Math.min(window.innerWidth - 158, rect.right - 150)) + 'px'
        box.style.top = (window.innerHeight - rect.bottom > 260 ? rect.bottom + 4 : Math.max(6, rect.top - 254)) + 'px'
      }}><Ellipsis size={17} /></button>
    <div id={id} ref={menu} popover="auto" className="schedule-menu" onClick={() => menu.current?.hidePopover()}>
      <button className="link" onClick={() => navigate('runs', task.id)}><Clock size={15} />运行记录</button>
      <button className="link" onClick={() => show({ kind: 'tasks', copy: task })}><Copy size={15} />复制任务</button>
      <button className="link" onClick={() => show({ kind: 'job', task })}><Braces size={16} />查看任务 JSON</button>
      <QualityButton task={task} />
      <VersionButton task={task} locked={locked} />
      <Delete resource="tasks" item={task} label="删除任务" />
    </div>
  </>
}
const modeLabels = { FULL: '全量', INCREMENTAL: '数字增量', TIME: '时间增量' }

export function Tasks() {
  const { tasks, sources, latestRuns, latestRunsReady, show } = useWorkspace()
  const latestByTask = new Map(latestRuns.map(run => [run.taskId, run]))
  const [query, search] = useState('')
  const [mode, setMode] = useState('')
  const [mapping, setMapping] = useState('')
  const rows = tasks.filter(t => (!mode || t.syncMode === mode) && (!mapping || (t.mappingMode || 'FIELD') === mapping)
    && matches(query, t.name, ...taskSources(t), t.targetTable, t.description))
  const schedule = useTaskSchedules(rows)
  const start = useStart()
  return <section className="card schedule-list schedule-task-list">
    <div className="toolbar">
      <SearchBox value={query} set={search} placeholder="搜索任务、来源表或目标表" />
      <select value={mapping} onChange={e => setMapping(e.target.value)} aria-label="筛选映射方式">
        <option value="">全部映射方式</option><option value="FIELD">字段映射</option><option value="SQL">SQL 映射</option>
      </select>
      <select value={mode} onChange={e => setMode(e.target.value)} aria-label="筛选读取方式">
        <option value="">全部读取方式</option>
        {Object.entries(modeLabels).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
      </select>
      <BatchButton /><span className="total">{rows.length} 个任务</span>
    </div>
    {schedule.toolbar}
    <Grid headers={['任务名称', '来源 → 目标', '读写方式', '调度计划', '最近运行', '操作']}
      empty={!rows.length && <Empty>{tasks.length ? '没有符合条件的任务' : '新建同步任务后，在这里配置调度并运行。'}</Empty>}>
      {rows.map(t => {
        const last = latestByTask.get(t.id)
        const locked = !latestRunsReady || (!!last && occupied(last))
        return <tr key={t.id}>
          <td><div className="task-check">{schedule.checkbox(t)}
            <button className="link name" onClick={() => show({ kind: 'tasks', item: t })}>{t.name}</button></div>
            {t.mappingMode === 'SQL' && <span className="badge tint-2">SQL 映射</span>}
            {!!t.warnings?.length && <button className="sql-warning-link" onClick={() => show({ kind: 'tasks', item: t })}
              data-level={t.issues?.[0]?.level} title={t.warnings.join('\n')}><TriangleAlert size={13} />{sqlIssueSummary(t)}</button>}
            {t.description && <small className="sub clip" title={t.description}>{t.description}</small>}</td>
          <td><span className="clip" title={sourceNames(t)}>{findName(sources, t.sourceId)} · {sourceNames(t)}</span>
            <small className="sub">→ {findName(sources, t.targetId)} · {t.targetTable}</small></td>
          <td>{modeLabels[t.syncMode]} · {t.writeMode === 'update' ? '插入或更新' : '追加'}
            {t.retryCount > 0 && <small className="sub">失败重试 {t.retryCount} 次 · 间隔 {t.retryIntervalSeconds} 秒</small>}</td>
          <td>{t.cron ? <><code>{t.cron}</code><small className="sub">{t.enabled ?
            t.nextRunTime ? '下次 ' + date(t.nextRunTime) : '已启用' : '已暂停'}</small></> : '手动'}</td>
          <td>{!latestRunsReady ? '状态未知' : last ? <>
            <button className="link" onClick={() => show({ kind: 'log', id: last.id })}><Status run={last} /></button>
            {last.qualityPending && <small className="sub">质量检测中</small>}
            {retrySummary(last) && <small className="sub">{retrySummary(last)}</small>}
          </> : '—'}</td>
          <td><div className="actions">
            <button className="link" disabled={locked} onClick={() => start(t)}>
              <Play size={13} />运行</button>
            <button className="link" onClick={() => show({ kind: 'tasks', item: t })}>编辑</button>
            <BackfillButton task={t} locked={locked} />
            <SchemaButton task={t} />
            <TaskMenu task={t} locked={locked} />
          </div></td>
        </tr>
      })}
    </Grid>
  </section>
}
export function Job({ task }: { task: Task }) {
  const query = useQuery<unknown>('/tasks/' + task.id + '/preview')
  return <Modal title={'DataX 配置预览 · ' + task.name} size="wide">
    <SqlWarnings result={task} saved />
    {query.loading ? <Loading /> : query.error ? <ErrorBox message={query.error} retry={query.reload} /> :
      <pre>{JSON.stringify(query.data, null, 2)}</pre>}
  </Modal>
}

export const triggerLabels = { CRON: '定时', WORKFLOW: '工作流', MANUAL: '手动', BACKFILL: '补数据' }

function RunActions({ run, reload }: { run: Run, reload?: () => void }) {
  const { tasks, show, refresh } = useWorkspace()
  const start = useStart()
  const task = tasks.find(item => item.id === run.taskId)
  if (!task || checkingQuality(run)) return null
  const unknown = run.status === 'UNKNOWN'
  if (unknown || (running(run) && !run.backfillId)) {
    const title = unknown ? '确认已停止' : '停止运行'
    const confirm = () => show({
      kind: 'confirm', title, label: unknown ? '已核对，标记失败' : '确认停止', danger: true,
      message: unknown
        ? '请先确认「' + run.taskName + '」实例 #' + run.id + ' 的 DataX 进程已停止，并核对目标表写入情况。' +
          '此操作不会终止进程，只将本次运行标记为失败并释放占用，不回滚数据，也不改变位点。'
        : '确认停止「' + run.taskName + '」的本次运行？已写入的数据不会自动回滚。',
      action: async () => {
        const path = '/runs/' + run.id
        if (unknown) await request(path + '/confirm-stopped', 'POST')
        else await request(path + '/cancellation', 'PUT')
        refresh()
        show({ kind: 'log', id: run.id })
      },
    })
    return <button type="button" className={reload ? 'danger' : 'link danger'} onClick={confirm}>
      {reload && (unknown ? <TriangleAlert size={15} /> : <CircleStop size={15} />)}{title}</button>
  }
  return <>
    <RecheckButton run={run} reload={reload} />
    {!run.backfillId && <button type="button" className={reload ? 'primary' : 'link'} onClick={() => start(task, run)}>
      {reload && <Play size={15} />}按当前配置运行</button>}
    {!running(run) && run.businessDate && canBackfill(task) &&
      <BackfillButton task={task} preset={{ from: run.businessDate, to: run.businessDate, label: '按原日补跑' }} />}
    {!reload && run.triggerType === 'BACKFILL' && <BackfillButton task={task} />}
  </>
}

export function RunTable({ rows, compact = false }: { rows: Run[], compact?: boolean }) {
  const { show } = useWorkspace()
  return <Grid headers={['任务名称', '状态', '触发方式', '开始时间', ...(compact ? [] : ['结束时间', '读取']), '估算写入', ...(compact ? [] : ['错误']), '操作']}
    empty={!rows.length && <Empty>暂无运行记录</Empty>}>
    {rows.map(r => <tr key={r.id}>
        <td><strong>{r.taskName}</strong>{!compact && <small className="sub">#{r.id}</small>}</td>
        <td><Status run={r} />
          {!compact && qualityLabel(r) && <small className="sub">{qualityLabel(r)}</small>}
          {retrySummary(r) && <small className="sub">{retrySummary(r)}</small>}</td>
        <td>{triggerLabels[r.triggerType] ?? r.triggerType}
          {r.backfillId && <small className="sub">补数据 #{r.backfillId}</small>}
          {!compact && r.businessDate && <small className="sub">业务日期 {r.businessDate}</small>}
        </td><td>{date(r.startTime || r.addedTime)}</td>
        {!compact && <><td>{date(r.endTime)}</td><td>{count(r.readCount)}</td></>}
        <td>{estimatedWrites(r)}</td>{!compact && <td>{count(r.errorCount)}</td>}
        <td><div className="actions">
          <button className="link" onClick={() => show({ kind: 'log', id: r.id })}>查看日志</button>
          {!compact && <RunActions run={r} />}
        </div></td>
      </tr>)}
  </Grid>
}
export function Runs({ filter, version }: { filter: number, version: number }) {
  const { tasks, projectId } = useWorkspace()
  const [task, setTask] = useState(filter)
  const [query, search] = useState('')
  const [status, setStatus] = useState('')
  const [trigger, setTrigger] = useState('')
  const [day, setDay] = useState('')
  const list = useHistory<HistoryPage<Run>>('/runs/page', {
    projectId, taskId: task || undefined, query, status, trigger, date: day,
  }, version, 4000)
  return <section className="card">
    <div className="toolbar">
      <HistorySearch set={search} placeholder="搜索任务、运行编号或业务日期" />
      <select aria-label="筛选任务" value={task} onChange={e => setTask(Number(e.target.value))}><option value={0}>全部任务</option>
        {tasks.map(t => <option key={t.id} value={t.id}>{t.name}</option>)}</select>
      <select aria-label="筛选状态" value={status} onChange={e => setStatus(e.target.value)}><option value="">全部状态</option>
        {Object.entries(statusLabel).map(([code, label]) => <option key={code} value={code}>{label}</option>)}</select>
      <select aria-label="筛选触发方式" value={trigger} onChange={e => setTrigger(e.target.value)}><option value="">全部触发方式</option>
        {Object.entries(triggerLabels).map(([code, label]) => <option key={code} value={code}>{label}</option>)}</select>
      <HistoryDate label="业务日期" value={day} set={setDay} />
      <HistoryPager data={list.data} go={list.go} />
    </div>
    <ErrorBox message={list.error} retry={list.reload} />
    {list.loading ? <Loading /> : list.data && <RunTable rows={list.data.rows} />}
  </section>
}

export function RunLog({ id }: { id: number }) {
  const { refresh } = useWorkspace()
  const [finishedId, setFinishedId] = useState<number>()
  const done = finishedId === id
  const detail = useQuery<Run>('/runs/' + id, 0, done ? undefined : 2500)
  const r = detail.data
  useEffect(() => {
    if (r && r.id === id && !occupied(r) && !done) {
      setFinishedId(id)
      refresh()
    }
  }, [r, id, done, refresh])
  return <Modal title={'运行日志 · #' + id} size="wide" actions={r && <RunActions run={r} reload={detail.reload} />}>
    {detail.loading && <Loading />}
    <ErrorBox message={detail.error} retry={detail.reload} />
    {r && <>
      <div className="toolbar plain"><h3>{r.taskName}</h3><Status run={r} /><small>{triggerLabels[r.triggerType]}触发</small>
        {qualityLabel(r) && <small>{qualityLabel(r)}</small>}
        <span className="total">{date(r.startTime || r.addedTime)} 至 {r.endTime ? date(r.endTime) : '—'}</span></div>
      <RunInfo run={r} />
      {r.status === 'RETRY_WAIT' && <p className="note">等待自动重试，仍占用目标表。重试沿用当前实例的业务日期和读取窗口。</p>}
      {r.status === 'UNKNOWN' && <p className="alert">请先确认 DataX 进程已停止并核对目标数据。核对前请勿重跑。</p>}
      <div className="run-stats"><span>读取 <b>{count(r.readCount)}</b></span><span>估算写入 <b>{estimatedWrites(r)}</b></span>
        <span>错误 <b>{count(r.errorCount)}</b></span></div>
      {r.message && <p className={r.status === 'FAILED' ? 'alert' : 'note'}>{r.message}</p>}
      <pre>{r.log || '暂无日志'}</pre>
    </>}
  </Modal>
}
