import { useEffect, useState } from 'react'
import { ChevronLeft, ChevronRight, X } from 'lucide-react'
import { useQuery } from './api'
import { SearchBox } from './ui'
import { historyPath, pageCount, type Filters, type HistoryPage } from './historyModel'
import type { InstanceRef } from './operationsModel'
import './history.css'

// 切换项目、日期和筛选条件时从第一页查询，不在截断后的列表上筛选。
export function useHistory<T extends HistoryPage<unknown>>(endpoint: string, filters: Filters,
  version: number, interval: number, size = 20) {
  const path = historyPath(endpoint, filters, size)
  const [position, set] = useState({ path, page: 1 })
  const page = position.path === path ? position.page : 1
  const result = useQuery<T>(path + '&page=' + page, version, interval)
  const current = result.data?.page ?? page
  useEffect(() => {
    if (position.path !== path || current !== page) set({ path, page: current })
  }, [position.path, path, page, current])
  return { ...result, go: (value: number) => set({ path, page: value }) }
}

export function InstanceName({ item }: { item: InstanceRef }) {
  return <><strong className="clip" title={item.name}>{item.name}</strong>
    <small className="sub">{item.objectType === 'TASK' ? '同步任务' : '工作流'}
      {item.runId ? ' · 实例 #' + item.runId : ' · 未生成实例'}</small></>
}

export function HistorySearch({ set, placeholder }: { set: (value: string) => void, placeholder: string }) {
  const [value, change] = useState('')
  useEffect(() => {
    const timer = window.setTimeout(() => set(value), 250)
    return () => window.clearTimeout(timer)
  }, [value, set])
  return <SearchBox value={value} set={change} placeholder={placeholder} />
}

export function HistoryDate({ label, value, set }: { label: string, value: string, set: (value: string) => void }) {
  return <div className="history-date">
    <label>{label}<input type="date" aria-label={label} min="1000-01-01" max="9998-12-31"
      value={value} onChange={e => set(e.target.value)} /></label>
    {value && <button className="icon" aria-label={'清除' + label} onClick={() => set('')}><X size={13} /></button>}
  </div>
}

export function HistoryPager({ data, go, compact }: {
  data?: HistoryPage<unknown>, go: (page: number) => void, compact?: boolean
}) {
  if (!data) return null
  const pages = pageCount(data)
  return <div className="history-pager" aria-label="分页">
    {!compact && <span>共 {data.total} 条</span>}
    {pages > 1 && <>
      <button className="icon" aria-label="上一页" disabled={data.page <= 1}
        onClick={() => go(data.page - 1)}><ChevronLeft size={15} /></button>
      <span aria-live="polite">{data.page} / {pages}</span>
      <button className="icon" aria-label="下一页" disabled={data.page >= pages}
        onClick={() => go(data.page + 1)}><ChevronRight size={15} /></button>
    </>}
  </div>
}
