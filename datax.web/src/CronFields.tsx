import { useState } from 'react'
import { CalendarClock } from 'lucide-react'
import { useQuery } from './api'
import { ErrorBox, Field, Loading } from './ui'
import { date } from './workspace'
import './scheduling.css'

const presets = [
  ['0 0 * * * *', '每小时整点'],
  ['0 0 2 * * *', '每天 02:00'],
  ['0 0 2 * * MON', '每周一 02:00'],
  ['0 0 2 1 * *', '每月 1 日 02:00'],
]
type Firing = { time: string, businessDate: string }

export function CronFields({ cron, setCron, enabled, enable }: {
  cron: string, setCron: (value: string) => void, enabled: boolean, enable: (value: boolean) => void
}) {
  const [preview, setPreview] = useState(false)
  const value = cron.trim()
  const times = useQuery<Firing[]>(preview && value ? '/schedules/preview?cron=' + encodeURIComponent(value) : '')
  function change(next: string) {
    setPreview(false)
    setCron(next)
    if (!next.trim()) enable(false)
  }
  return <>
    <Field title="Cron 表达式" hint="秒 分 时 日 月 星期，留空时仅手动运行">
      <input value={cron} onChange={e => change(e.target.value)} placeholder="例如 0 0 2 * * *" maxLength={100} />
    </Field>
    <Field title="常用计划">
      <select value={presets.some(([c]) => c === value) ? value : value ? 'custom' : ''} onChange={e => change(e.target.value)}>
        <option value="">仅手动运行</option>
        {presets.map(([c, label]) => <option value={c} key={c}>{label}</option>)}
        {value && <option value="custom" disabled>自定义</option>}
      </select>
    </Field>
    {value && <div className="full cron-actions">
      <label className="check"><input type="checkbox" checked={enabled} onChange={e => enable(e.target.checked)} />启用定时调度</label>
      <button type="button" className="link" aria-expanded={preview} onClick={() => setPreview(!preview)}>
        <CalendarClock size={15} />{preview ? '收起预览' : '预览未来 5 次'}
      </button>
      <small>北京时间（UTC+8） · 业务日期取计划执行日的前一天</small>
    </div>}
    {preview && <div className="full" aria-live="polite">
      {times.loading && <Loading />}
      <ErrorBox message={times.error} retry={times.reload} />
      {times.data && <div className="cron-times">{times.data.map(t => <div key={t.time}>
        <strong>{date(t.time)}</strong><small className="sub">业务日期 {t.businessDate}</small>
      </div>)}</div>}
    </div>}
  </>
}
