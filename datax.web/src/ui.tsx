import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { AlertCircle, Inbox, LoaderCircle, Plus, Search, Trash2, X } from 'lucide-react'
import { databaseLabel, dbLabel, reason, request, type Project, type Resource, type Run } from './api'
import { type Panel, useWorkspace, labels } from './workspace'
import { useWorkflowWarnings } from './WorkflowWarnings'

export const statusLabel = {
  SUCCEEDED: '成功', FAILED: '失败', CANCELLED: '已取消', RUNNING: '运行中', QUEUED: '排队中',
  RETRY_WAIT: '等待重试',
}
export function Status({ run }: { run?: Pick<Run, 'status'> }) {
  return run ? <span className={'badge dot ' + run.status}>{statusLabel[run.status]}</span> : <span className="muted">未运行</span>
}
export function SearchBox({ value, set, placeholder }: { value: string, set: (v: string) => void, placeholder: string }) {
  return <label className="search"><Search size={16} /><input type="search" aria-label={placeholder} value={value}
    onChange={e => set(e.target.value)} placeholder={placeholder} /></label>
}
export function Add({ children, click }: { children: ReactNode, click: () => void }) {
  return <button className="primary" onClick={click}><Plus size={16} />{children}</button>
}
export function Delete({ resource, item, label }: { resource: Resource, item: Project, label?: string }) {
  const { show, refresh, notify } = useWorkspace()
  return <button className={label ? 'link danger' : 'icon danger'} aria-label={'删除' + item.name} title="删除" onClick={() =>
    show({ kind: 'confirm', title: '删除' + (resource === 'projects' ? '项目' : labels[resource]),
      label: '确认删除', danger: true, message: '确认删除「' + item.name + '」？删除后该记录将从列表中移除。',
      action: async () => {
        await request('/' + resource + '/' + item.id, 'DELETE')
        refresh()
        notify('已删除「' + item.name + '」')
        show(null)
      },
    })}><Trash2 size={15} />{label}</button>
}
export function Empty({ children = '暂无数据', action }: { children?: ReactNode, action?: ReactNode }) {
  return <div className="empty"><Inbox size={34} strokeWidth={1.45} />{children}{action}</div>
}
export function Loading() {
  return <div className="empty"><LoaderCircle className="spin" size={22} />加载中…</div>
}
export function ErrorBox({ message, retry }: { message?: string, retry?: () => void }) {
  return message ? <div className="alert" role="alert"><AlertCircle size={16} /><span>{message}</span>
    {retry && <button className="link" onClick={retry} type="button">重试</button>}</div> : null
}
export function Grid({ headers, children, empty }: { headers: string[], children: ReactNode, empty?: ReactNode }) {
  return <div className="scroll-x"><table><thead><tr>{headers.map(h => <th key={h}>{h}</th>)}</tr></thead>
    <tbody>{empty ? <tr><td colSpan={headers.length}>{empty}</td></tr> : children}</tbody></table></div>
}

interface ModalProps {
  title: string
  children: ReactNode
  size?: 'wide' | 'large' | 'small'
  submit?: () => Promise<void>
  disabled?: boolean
  label?: string
  danger?: boolean
  actions?: ReactNode
  onClose?: () => void
}

export function Modal({ title, children, size, submit, disabled, label, danger, actions, onClose }: ModalProps) {
  const { show } = useWorkspace()
  const close = onClose ?? (() => show(null))
  const dialog = useRef<HTMLDialogElement>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  useEffect(() => {
    const node = dialog.current
    if (!node) return
    node.showModal()
    return () => node.close()
  }, [])
  async function handle(event: FormEvent) {
    event.preventDefault()
    if (busy || disabled || !submit) return
    setBusy(true)
    setError('')
    try {
      await submit()
    } catch (err) {
      setError(reason(err))
    } finally {
      setBusy(false)
    }
  }
  return <dialog ref={dialog} className={size} aria-label={title} onCancel={event => {
    event.preventDefault()
    if (!busy) close()
  }}>
    <form onSubmit={handle}>
      <header><h2>{title}</h2><button aria-label="关闭" type="button" className="icon" disabled={busy} onClick={close}><X size={18} /></button></header>
      <div className="modal-body"><fieldset disabled={busy}>{children}</fieldset></div>
      <ErrorBox message={error} />
      <footer>{actions}<span className="spacer" />
        <button type="button" onClick={close} disabled={busy}>{submit ? '取消' : '关闭'}</button>
        {submit && <button className={danger ? 'destructive' : 'primary'} disabled={disabled || busy} type="submit">
          {busy && <LoaderCircle size={15} className="spin" />}{label || '保存'}
        </button>}
      </footer>
    </form>
  </dialog>
}
export function Confirm({ panel }: { panel: Extract<Panel, { kind: 'confirm' }> }) {
  const { checking, details } = useWorkflowWarnings(panel.workflow)
  return <Modal title={panel.title} size={details ? undefined : 'small'} submit={panel.action} label={panel.label}
    disabled={checking} danger={panel.danger}>
    <p className="confirm-copy">{panel.message}</p>{details}</Modal>
}

export function Field({ title, hint, children, wide = false, required = false }:
  { title: string, hint?: string, children: ReactNode, wide?: boolean, required?: boolean }) {
  return <label className={'field' + (wide ? ' full' : '')}><span>{title}{required && <em> *</em>}</span>
    {children}{hint && <small>{hint}</small>}</label>
}
export function SourceSelect({ value, set }: { value: number, set: (id: number) => void }) {
  const { sources } = useWorkspace()
  return <select required value={value || ''} onChange={e => set(Number(e.target.value))}>
    <option value="" disabled>请选择数据源</option>
    {sources.map(s => <option key={s.id} value={s.id}>{s.name} · {dbLabel(s)} · {databaseLabel(s)}</option>)}</select>
}
export function TableSelect({ value, set, tables, loading, disabled }:
  { value: string, set: (name: string) => void, tables?: string[], loading: boolean, disabled: boolean }) {
  return <select required disabled={disabled || loading} value={value} onChange={e => set(e.target.value)}>
    <option value="" disabled>{loading ? '加载中…' : tables?.length === 0 ? '暂无可用表' : '请选择表'}</option>
    {tables?.map(t => <option value={t} key={t}>{t}</option>)}
  </select>
}
export function useSave(resource: Resource, item?: Project) {
  const { projectId, selectProject, show, refresh, notify } = useWorkspace()
  return async (value: object) => {
    const body = resource === 'projects' ? value : { projectId, ...value }
    const saved = await request<Project>('/' + resource + (item ? '/' + item.id : ''), item ? 'PUT' : 'POST', body)
    show(null)
    if (resource === 'projects' && !item && saved?.id) selectProject(saved.id)
    notify(item ? '修改已保存' : '创建成功')
    refresh()
  }
}
