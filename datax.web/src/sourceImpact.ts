import type { Source } from './api'
import type { CursorChoice, CursorRange } from './watermark'

type Address = Pick<Source, 'dbType' | 'host' | 'port' | 'databaseName' | 'schemaName'>
type Reference = { id: number, name: string }
type IncrementalTask = Reference & CursorRange & { watermark: string, direction: 'SOURCE' | 'TARGET' | 'BOTH' }
export type CursorChoices = Record<number, CursorChoice | undefined>

export interface SourceImpact {
  endpoint: string
  assets: Reference[]
  tasks: Reference[]
  incrementalTasks: IncrementalTask[]
  workflows: Reference[]
  token: string
  busy: boolean
}

export function watermarkChoices(tasks: IncrementalTask[], choices: CursorChoices) {
  const rows = []
  for (const task of tasks) {
    const choice = choices[task.id]
    if (!choice?.watermark.trim() || (choice.watermarkAction === 'KEEP' && choice.watermark !== task.watermark)) return
    rows.push({ taskId: task.id, expectedWatermark: task.watermark, ...choice })
  }
  return rows
}

export function sourceEndpoint(address: Address) {
  const schema = address.dbType === 'POSTGRESQL' ? '.' + (address.schemaName.trim() || 'public') : ''
  return address.host.trim().toLowerCase() + ':' + address.port + '/' + address.databaseName.trim() + schema
}

export function confirmationKey(impact: SourceImpact | undefined, endpoint: string) {
  if (!impact || (!impact.assets.length && !impact.tasks.length && !impact.workflows.length)) return ''
  return impact.token + '|' + endpoint
}
