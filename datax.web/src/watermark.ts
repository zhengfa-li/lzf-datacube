import type { Task } from './api'

export type CursorRange = Pick<Task, 'syncMode' | 'sourceId' | 'sourceTable' | 'targetId' | 'targetTable' | 'watermarkColumn'>
export type CursorChoice = { watermarkAction: 'KEEP' | 'RESET', watermark: string }

export function changedRange(before: CursorRange, after: CursorRange) {
  return before.syncMode !== 'FULL' && after.syncMode !== 'FULL' && (
    before.sourceId !== after.sourceId || before.sourceTable !== after.sourceTable ||
    before.targetId !== after.targetId || before.targetTable !== after.targetTable ||
    before.syncMode !== after.syncMode || before.watermarkColumn !== after.watermarkColumn)
}

// 只在主动变更位点时校验原值，普通保存不能覆盖任务运行期间推进的位点。
export function watermarkUpdate(current: Pick<Task, 'syncMode' | 'watermark'> | undefined, editedStart?: string, choice?: CursorChoice) {
  if (!current || current.syncMode === 'FULL') return {}
  if (!choice && (editedStart === undefined || current.watermark === editedStart.trim())) return {}
  return { watermarkAction: choice?.watermarkAction ?? 'RESET', expectedWatermark: current.watermark }
}

// 回滚始终使用左侧选中版本，即使右侧对比的是另一个历史版本。
export function previousRange(rows: { field: string, from: unknown }[]): CursorRange | undefined {
  const range = Object.fromEntries(rows.map(row => [row.field, row.from]))
  if ((range.syncMode === 'TIME' || range.syncMode === 'INCREMENTAL' || range.syncMode === 'FULL')
    && typeof range.sourceId === 'number' && typeof range.sourceTable === 'string'
    && typeof range.targetId === 'number' && typeof range.targetTable === 'string'
    && typeof range.watermarkColumn === 'string') return range as CursorRange
  return undefined
}
