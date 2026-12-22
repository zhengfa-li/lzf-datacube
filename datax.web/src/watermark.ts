import type { Task } from './api'

export type CursorRange = Pick<Task, 'syncMode' | 'sourceId' | 'sourceTable' | 'targetId' | 'targetTable' | 'watermarkColumn'>
export type CursorChoice = { watermarkAction: 'KEEP' | 'RESET', watermark: string }

export function changedRange(before: CursorRange, after: CursorRange) {
  return before.syncMode !== 'FULL' && after.syncMode !== 'FULL' && (
    before.sourceId !== after.sourceId || before.sourceTable !== after.sourceTable ||
    before.targetId !== after.targetId || before.targetTable !== after.targetTable ||
    before.syncMode !== after.syncMode || before.watermarkColumn !== after.watermarkColumn)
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
