import { Field } from './ui'
import { timeValue, validTime } from './taskSchedule'
import { findName, useWorkspace } from './workspace'
import type { CursorChoice, CursorRange } from './watermark'

interface Props {
  current: CursorRange & { watermark: string }
  next: CursorRange
  value?: CursorChoice
  change: (choice?: CursorChoice) => void
  dateOnly?: boolean
}

export function WatermarkChoice(props: Props) {
  const { current, next } = props
  const { sources } = useWorkspace()
  const describe = (row: CursorRange) => findName(sources, row.sourceId) + '.' + row.sourceTable +
    '（' + row.watermarkColumn + '） → ' + findName(sources, row.targetId) + '.' + row.targetTable
  return <div className="note full">
    <strong>增量范围已变更，当前位点为 {current.watermark}</strong>
    <div>原范围　{describe(current)}</div>
    <div>新范围　{describe(next)}</div>
    <p>保留位点可能漏掉历史记录，起点前移可能重复写入。保存时不会自动补数据。</p>
    <CursorFields {...props} />
  </div>
}

export function CursorFields({ current, next, value, change, dateOnly = false }: Props) {
  const timed = next.syncMode === 'TIME'
  const canKeep = current.syncMode === next.syncMode && (!timed || validTime(current.watermark, dateOnly))
  const reset = (watermark: string) => change({ watermarkAction: 'RESET', watermark })
  return <>
    <Field title="位点处理" required>
      <select required value={value?.watermarkAction ?? ''} onChange={e => {
        if (e.target.value === 'KEEP') change({ watermarkAction: 'KEEP', watermark: current.watermark })
        else reset('')
      }}>
        <option disabled value="">请选择如何处理原位点</option>
        <option value="KEEP" disabled={!canKeep}>{canKeep ? '保留原位点 ' + current.watermark : '位点格式不兼容，无法保留'}</option>
        <option value="RESET">重新指定起点</option>
      </select>
    </Field>
    {value?.watermarkAction === 'RESET' && <Field title={timed ? '新时间起点（UTC+8）' : '新增量起点'} required
      hint={timed ? '时间起点包含在内，DATE 字段请填零点。' : '读取严格大于该整数的记录，可填负数。'}>
      {timed ? <input required type={dateOnly ? 'date' : 'datetime-local'} step="1"
        value={dateOnly ? value.watermark.slice(0, 10) : value.watermark.replace(' ', 'T')}
        onChange={e => reset(dateOnly && e.target.value ? e.target.value + ' 00:00:00' : timeValue(e.target.value))} />
        : <input required pattern="-?[0-9]{1,20}" value={value.watermark} onChange={e => reset(e.target.value)} />}
    </Field>}
  </>
}
