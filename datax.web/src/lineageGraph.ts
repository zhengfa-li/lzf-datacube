import type { Asset, Source, Task } from './api'
import type { Graph as WorkflowGraph } from './workflowGraph'

type Identity = Pick<Asset, 'sourceId' | 'tableName'>
export interface TableNode extends Identity {
  key: string
  asset?: Asset
  sourceIds: Set<number>
  assetIds: Set<number>
  upstream: Map<string, Task[]>
  downstream: Map<string, Task[]>
}
export type Graph = Map<string, TableNode>
export type Direction = 'upstream' | 'downstream'
export interface Relation {
  table: TableNode
  depth: number
  via: Task[]
  previous?: Relation
}
export const tableKey = (sourceId: number, table: string) => sourceId + ':' + table

type Endpoints = Pick<Source, 'id' | 'endpointKey'>[]

// 连接账号不同但物理库相同时合并。缺少端点信息时按数据源隔离，保留表名大小写。
export function tableIdentity(sources: Endpoints) {
  const endpoints = new Map(sources.map(s => [s.id, s.endpointKey]))
  return (id: number, table: string) => {
    const endpoint = endpoints.get(id)
    return endpoint ? 'db:' + endpoint + ':' + table : tableKey(id, table)
  }
}

export interface DependencyWarning {
  kind: 'WRITE_WRITE' | 'WRITE_READ' | 'REVERSED' | 'EXTERNAL'
  writer: Task
  other: Task
}

/** 与血缘图共用表标识和 SQL 来源。只在同一项目的已知任务间分析，不推断未知来源。 */
export function dependencyWarnings(flow: WorkflowGraph, tasks: Task[], sourceTables: (task: Task) => string[], sources: Endpoints = []) {
  const identify = tableIdentity(sources)
  const warnings: DependencyWarning[] = []
  const members = new Map(flow.nodes.flatMap(n => n.type === 'TASK' && n.taskId ? [[n.taskId, n] as const] : []))
  const writers = new Map<string, Task[]>()
  const outgoing = new Map(flow.nodes.map(n => [n.id, [] as string[]]))
  for (const edge of flow.edges) outgoing.get(edge.source)?.push(edge.target)
  for (const task of tasks) {
    const key = identify(task.targetId, task.targetTable)
    if (!writers.has(key)) writers.set(key, [])
    writers.get(key)!.push(task)
  }
  // 可通过中间节点串行到达的两个任务不会并行。续跑保留原路径，排除已写入的节点。
  const after = new Map<number, Set<string>>()
  for (const [id, node] of members) {
    if (node.status === 'SUCCEEDED' || node.qualityBlocked) continue
    const reachable = new Set([node.id])
    for (const current of reachable) {
      for (const next of outgoing.get(current) ?? []) reachable.add(next)
    }
    after.set(id, reachable)
  }
  const before = (a: Task, b: Task) => after.get(a.id)?.has(members.get(b.id)!.id)
  for (const other of tasks) {
    if (!after.has(other.id)) continue
    for (const writer of writers.get(identify(other.targetId, other.targetTable)) ?? []) {
      if (writer.id < other.id && after.has(writer.id) && !before(writer, other) && !before(other, writer)) {
        warnings.push({ kind: 'WRITE_WRITE', writer, other })
      }
    }
    for (const table of new Set(sourceTables(other))) {
      const inputs = writers.get(identify(other.sourceId, table)) ?? []
      const internal = inputs.some(t => t.id !== other.id && members.has(t.id))
      for (const writer of inputs) {
        if (writer.id === other.id) continue
        if (!members.has(writer.id)) {
          if (!internal || members.get(other.id)?.external?.taskId === writer.id) {
            warnings.push({ kind: 'EXTERNAL', writer, other })
          }
        } else if (after.has(writer.id) && !before(writer, other)) {
          warnings.push({ kind: before(other, writer) ? 'REVERSED' : 'WRITE_READ', writer, other })
        }
      }
    }
  }
  return warnings
}

export function buildLineage(assets: Asset[], tasks: Task[], sourceTables: (task: Task) => string[], sources: Endpoints = []) {
  const identify = tableIdentity(sources)
  const graph: Graph = new Map()
  function table(sourceId: number, tableName: string) {
    const key = identify(sourceId, tableName)
    const existing = graph.get(key)
    if (existing) {
      existing.sourceIds.add(sourceId)
      return existing
    }
    const node: TableNode = { key, sourceId, tableName, sourceIds: new Set([sourceId]), assetIds: new Set(),
      upstream: new Map(), downstream: new Map() }
    graph.set(key, node)
    return node
  }
  for (const asset of assets) {
    const node = table(asset.sourceId, asset.tableName)
    node.asset ??= asset
    node.assetIds.add(asset.id)
  }
  for (const task of tasks) {
    const target = table(task.targetId, task.targetTable)
    for (const name of new Set(sourceTables(task))) {
      const source = table(task.sourceId, name)
      const links = source.downstream.get(target.key) ?? []
      links.push(task)
      source.downstream.set(target.key, links)
      target.upstream.set(source.key, links)
    }
  }
  return graph
}

// 按最少跳数分层。多路径和循环都按表去重，任务总数保留全部分支。
export function trace(graph: Graph, root: TableNode, direction: Direction) {
  const seen = new Set([root.key])
  const queue: Relation[] = [{ table: root, depth: 0, via: [] }]
  const tasks = new Map<number, Task>()
  let cycle = false
  for (const current of queue) {
    for (const [key, links] of current.table[direction]) {
      for (const task of links) tasks.set(task.id, task)
      if (key === root.key) cycle = true
      if (seen.has(key)) continue
      const table = graph.get(key)
      if (!table) continue
      seen.add(key)
      queue.push({ table, depth: current.depth + 1, previous: current, via: links })
    }
  }
  return { tables: queue.slice(1), tasks: [...tasks.values()], cycle }
}

export function pathOf(relation: Relation, direction: Direction) {
  const chain: TableNode[] = []
  for (let part: Relation | undefined = relation; part; part = part.previous) chain.push(part.table)
  return direction === 'upstream' ? chain : chain.reverse()
}
