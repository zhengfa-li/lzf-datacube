import { useState } from 'react'
import { createPortal } from 'react-dom'
import { ArrowRight, History, RefreshCw, RotateCcw } from 'lucide-react'
import { request, useQuery, type Task } from './api'
import { Empty, ErrorBox, Loading, Modal } from './ui'
import { date, useWorkspace } from './workspace'
import type { Workflow } from './workflowGraph'
import { versionLabel, versionText, type VersionField, type VersionSummary } from './versionFields'
import { changedRange, previousRange, type CursorChoice } from './watermark'
import { WatermarkChoice } from './WatermarkChoice'
import './Versions.css'

type Props = ({ task: Pick<Task, 'id' | 'name' | 'projectId'> } | { flow: Pick<Workflow, 'id' | 'name' | 'projectId'> }) &
  { onRestored?: () => void, locked?: boolean, snapshot?: number, baseline?: number }

export function VersionButton(props: Props) {
  const [open, toggle] = useState(false)
  const label = props.baseline ? '查看版本差异 · V' + props.baseline
    : props.snapshot ? '运行配置 V' + props.snapshot : '配置版本'
  return <>
    <button type="button" className="link" title={props.baseline ? '对比打开编辑页时的版本和最新版本'
      : props.snapshot ? '查看运行配置并与当前版本对比' : '查看、对比和回滚配置'}
      onClick={() => toggle(true)}>
      <History size={14} />{label}</button>
    {open && createPortal(<VersionDialog input={props} close={() => toggle(false)} />, document.body)}
  </>
}

function VersionDialog({ input, close }: { input: Props, close: () => void }) {
  const { sources, tasks, refresh, notify } = useWorkspace()
  const item = 'task' in input ? input.task : input.flow
  const type = 'task' in input ? 'TASK' : 'WORKFLOW'
  const scope = { projectId: item.projectId, type, resourceId: item.id }
  const query = '?projectId=' + item.projectId + '&type=' + type + '&resourceId=' + item.id
  const history = useQuery<VersionSummary[]>('/versions' + query)
  const versions = history.data ?? []
  const latest = versions[0]?.versionNo ?? 0
  const [selected, select] = useState(0)
  const [other, compare] = useState(0)
  const [all, showAll] = useState(!!input.snapshot)
  const [confirming, confirm] = useState(false)
  const [choice, choose] = useState<CursorChoice>()
  const fixed = input.baseline || input.snapshot
  const from = fixed || selected || versions[1]?.versionNo || latest
  const to = other || latest
  const single = from === to
  const diff = useQuery<VersionField[]>(from && to ? '/versions/diff' + query + '&from=' + from + '&to=' + to : '')
  const fields = diff.data ?? []
  const changes = fields.filter(row => row.changed)
  const rows = all || single ? fields : changes
  const current = type === 'TASK' ? tasks.find(t => t.id === item.id) : undefined
  const previous = current && previousRange(fields)
  const incompatible = current && previous && previous.syncMode !== current.syncMode
  const review = current && previous && !incompatible && changedRange(current, previous)

  async function restore() {
    const version = await request<number>('/versions/rollback', 'POST', {
      ...scope, versionNo: from, expectedVersion: latest,
      ...(review ? { ...choice, expectedWatermark: current?.watermark } : {}),
    })
    close()
    refresh()
    input.onRestored?.()
    notify('已回滚至 V' + from + '，生成新版本 V' + version)
  }

  if (confirming) return <Modal key="restore" title={'回滚配置 · ' + item.name} onClose={() => confirm(false)}
    submit={restore} disabled={input.locked || !!incompatible} label={'确认回滚至 V' + from}>
    <p className="confirm-copy">将用 V{from} 的定义和调度设置替换当前 V{latest}，并保留历史，生成 V{latest + 1}。</p>
    {incompatible ? <ErrorBox message="同步模式已变化，请先编辑任务并核对增量位点。" />
      : review && current && previous ? <WatermarkChoice current={current} next={previous} value={choice} change={choose} />
        : <p className="note">{type === 'TASK' ? '保留当前增量位点。'
          : '只恢复工作流的编排和调度。节点仍引用任务的当前配置。'}回滚后不会立即运行。</p>}
  </Modal>

  return <Modal key="history" title={(input.snapshot ? '运行配置 V' + input.snapshot : '配置版本') + ' · ' + item.name} size="wide" onClose={close}
    actions={<button type="button" onClick={() => { compare(0); select(0); history.reload(); diff.reload() }}
      disabled={history.busy || diff.busy}><RefreshCw size={14} />刷新</button>}
    submit={!fixed && from && from < latest ? async () => { choose(undefined); confirm(true) } : undefined}
    disabled={input.locked || !diff.data || history.busy || !!history.error || !!diff.error || diff.busy}
    label={'回滚至 V' + from}>
    {input.baseline && <p className="note">编辑时打开的是 V{input.baseline}。此处只对比已保存的版本，关闭后可继续查看未保存的修改。</p>}
    {history.loading && <Loading />}
    <ErrorBox message={history.error} retry={history.reload} />
    {!history.loading && !history.error && !latest && <Empty>暂无历史版本。下次保存时会同时记录修改前后的配置。</Empty>}
    {!!latest && <div className="versions-layout">
      <div className="versions-list" aria-label="版本列表">
        {versions.map(v => <button key={v.versionNo} type="button" aria-pressed={(fixed ? to : from) === v.versionNo}
          onClick={() => { if (fixed) compare(v.versionNo); else { select(v.versionNo); compare(0) } }}>
          <span>V{v.versionNo}{v.versionNo === latest && <span className="badge">当前</span>}</span>
          <small>{date(v.addedTime)}</small>
          {v.restoredFrom && <small><RotateCcw size={11} /> 从 V{v.restoredFrom} 回滚</small>}
        </button>)}
      </div>
      <div>
        <div className="toolbar plain">
          <strong>V{from}</strong><ArrowRight size={14} className="muted" />
          <select aria-label="对比版本" value={to} onChange={e => compare(Number(e.target.value))}>
            {versions.map(v => <option key={v.versionNo} value={v.versionNo}>
              V{v.versionNo}{v.versionNo === latest ? ' · 当前' : ''}{v.versionNo === from ? ' · 查看配置' : ''}
            </option>)}
          </select>
          {!single && diff.data && <>
            <small>{changes.length} 项变化</small>
            <label className="check total"><input type="checkbox" checked={all}
              onChange={e => showAll(e.target.checked)} />显示全部</label>
          </>}
        </div>
        {diff.loading && <Loading />}
        <ErrorBox message={diff.error} retry={diff.reload} />
        {diff.data && !diff.error && (rows.length ? <div className="versions-table" key={from + '-' + to}>
          <table>
            <thead><tr><th>配置项</th><th>V{from}{single ? ' 配置' : ''}</th>{!single && <th>V{to}</th>}</tr></thead>
            <tbody>{rows.map(row => <tr key={row.field} className={row.changed ? 'is-changed' : ''}>
              <td>{versionLabel(row.field)}</td>
              <td>{versionText(row.field, row.from, sources, tasks)}</td>
              {!single && <td>{versionText(row.field, row.to, sources, tasks)}</td>}
            </tr>)}</tbody>
          </table>
        </div> : <Empty>两个版本的配置一致</Empty>)}
        <small className="versions-hint">{input.locked ? '运行或补数据期间仅可查看。' : ''}
          {type === 'TASK' ? '增量位点独立记录，SQL 字符串常量已隐藏。' : '节点任务名称按当前工作空间显示。'}
          {!fixed && from < latest && to !== latest && ' 回滚会替换当前 V' + latest + '。'}
        </small>
      </div>
    </div>}
  </Modal>
}
