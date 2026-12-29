import { createContext, useContext } from 'react'
import type { Asset, Health, Layer, Project, Run, RunSummary, Source, Task } from './api'
import type { Graph } from './workflowGraph'

export const labels = {
  home: '运行总览', overview: '概览', projects: '工作空间', sources: '数据源', assets: '数据目录',
  layers: '数据分层', tasks: '同步任务', workflows: '工作流', runs: '运行记录',
  operations: '运维中心', lineage: '数据血缘',
}
export type Page = keyof typeof labels
export type Panel =
  | { kind: 'projects', item?: Project }
  | { kind: 'sources', item?: Source }
  | { kind: 'layers', item?: Layer }
  | { kind: 'assets', item?: Asset, sourceId?: number, tableName?: string, layerId?: number }
  | { kind: 'tasks', item?: Task, copy?: Task, asset?: Asset, asTarget?: boolean }
  | { kind: 'batch', sourceId?: number }
  | { kind: 'schema-check', task: Task }
  | { kind: 'schema', source: Source, table?: string }
  | { kind: 'job', task: Task }
  | { kind: 'log', id: number }
  | { kind: 'missed', objectType: 'TASK' | 'WORKFLOW', objectId: number, from: string, to: string }
  | { kind: 'confirm', title: string, message: string, label: string, danger?: boolean, workflow?: Graph, action: () => Promise<void> }

export type ProjectTarget = Extract<Panel, { kind: 'log' | 'missed' }> | { kind: 'workflow-run', id: number } | { kind: 'switch' }

export interface Workspace {
  projectId: number
  project?: Project
  projects: Project[]
  sources: Source[]
  assets: Asset[]
  tasks: Task[]
  layers: Layer[]
  latestRuns: RunSummary[]
  latestRunsReady: boolean
  setWorkflowDirty: (dirty: boolean) => void
  health?: Health
  refresh: () => void
  selectProject: (id: number, target?: ProjectTarget) => void
  navigate: (page: Page, filter?: number) => void
  show: (item: Panel | null) => void
  notify: (message: string, error?: boolean) => void
}

export const Context = createContext<Workspace | null>(null)
export function useWorkspace() {
  const value = useContext(Context)
  if (!value) throw new Error('未初始化工作台')
  return value
}
export function findName(list: Project[], id: number) {
  return list.find(i => i.id === id)?.name || '—'
}
export const date = (value?: string) => value ? value.replace('T', ' ').slice(0, 19) : '—'
export const count = (value: number) => (value ?? 0).toLocaleString('zh-CN')
export const estimatedWrites = (run: Run) => run.status === 'SUCCEEDED' ? count(run.writeCount)
  : run.status === 'FAILED' || run.status === 'CANCELLED' || run.status === 'UNKNOWN' ? '未知' : '—'
export function matches(query: string, ...values: (string | null | undefined)[]) {
  return values.some(v => (v || '').toLowerCase().includes(query.trim().toLowerCase()))
}
