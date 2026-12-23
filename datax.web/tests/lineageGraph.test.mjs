import { test } from 'node:test'
import assert from 'node:assert/strict'
import { taskSources } from '../src/api.ts'
import { buildLineage, dependencyWarnings, pathOf, tableKey, trace } from '../src/lineageGraph.ts'
import { addTask, blankGraph, sequence } from '../src/workflowGraph.ts'

function task(id, sourceTable, targetTable) {
  return { id, sourceId: 1, targetId: 1, sourceTable, targetTable, mappingMode: 'FIELD' }
}

test('单表、SQL 联表和重复任务边保留所有任务，数据源及大小写隔离', () => {
  const sql = { ...task(11, 'orders', 'daily'), mappingMode: 'SQL', sourceTables: ['orders', 'users', 'orders'] }
  const assets = [{ id: 2, sourceId: 1, tableName: 'orders' }, { id: 3, sourceId: 2, tableName: 'orders' }]
  const graph = buildLineage(assets, [sql, task(12, 'orders', 'daily'), task(13, 'Orders', 'weekly')], taskSources)
  const daily = graph.get(tableKey(1, 'daily'))
  const up = trace(graph, daily, 'upstream')
  assert.equal(up.tables.length, 2)
  assert.deepEqual(up.tables.map(t => t.table.tableName), ['orders', 'users'])
  assert.equal(up.tasks.length, 2)
  assert.equal(up.tables[0].via.length, 2)
  assert.equal(up.tables[0].table.asset.id, 2)
  assert.equal(graph.get(tableKey(2, 'orders')).downstream.size, 0)
  assert.equal(graph.get(tableKey(1, 'Orders')).downstream.size, 1)
})

test('分支汇合按表去重，保留所有受影响任务，双向路径按真实数据流展示', () => {
  const graph = buildLineage([], [task(1, 'A', 'B'), task(2, 'A', 'C'), task(3, 'B', 'D'), task(4, 'C', 'D')], taskSources)
  const down = trace(graph, graph.get('1:A'), 'downstream')
  const up = trace(graph, graph.get('1:D'), 'upstream')
  assert.equal(down.cycle, false)
  assert.equal(down.tasks.length, 4)
  assert.deepEqual(down.tables.map(item => item.depth), [1, 1, 2])
  assert.deepEqual(pathOf(down.tables[2], 'downstream').map(t => t.tableName), ['A', 'B', 'D'])
  assert.deepEqual(pathOf(up.tables[2], 'upstream').map(t => t.tableName), ['A', 'B', 'D'])
})

test('存在直接和间接双路径时优先最少跳数，循环不重复计入中心表', () => {
  const graph = buildLineage([], [task(1, 'A', 'B'), task(2, 'B', 'C'), task(3, 'A', 'C'), task(4, 'C', 'A')], taskSources)
  const result = trace(graph, graph.get('1:A'), 'downstream')
  assert.equal(result.cycle, true)
  assert.deepEqual(result.tables.map(t => t.depth), [1, 1])
  assert.equal(result.tasks.length, 4)
})

function branches(...ids) {
  const graph = ids.reduce((g, id) => addTask(g, id), blankGraph())
  graph.edges = ids.flatMap(id => [
    { source: 'start', target: 't_' + id }, { source: 't_' + id, target: 'end' },
  ])
  return graph
}

function warnings(graph, tasks) {
  return dependencyWarnings(graph, tasks, taskSources).map(w => [w.kind, w.writer.id, w.other.id])
}

test('并行多写按任务对去重，串行和间接串行均无冲突', () => {
  const list = [task(3, 'C', 'target'), task(1, 'A', 'target'), task(2, 'B', 'target')]
  const flow = branches(1, 2, 3)
  const original = structuredClone(flow)
  assert.deepEqual(warnings(flow, list).sort(), [
    ['WRITE_WRITE', 1, 2], ['WRITE_WRITE', 1, 3], ['WRITE_WRITE', 2, 3],
  ])
  assert.deepEqual(flow, original)
  assert.deepEqual(warnings(sequence(flow), list), [])
})

test('SQL 联表可同时命中未连线的上游和工作流外部依赖，重复来源只提示一次', () => {
  const list = [task(11, 'orders', 'ods_orders'), task(12, 'customers', 'dim'),
    { ...task(13, 'ignored', 'detail'), mappingMode: 'SQL', sourceTables: ['ods_orders', 'dim', 'dim'] }]
  const flow = branches(11, 13)
  assert.deepEqual(warnings(flow, list), [['WRITE_READ', 11, 13], ['EXTERNAL', 12, 13]])
  assert.deepEqual(warnings(sequence(flow), list), [['EXTERNAL', 12, 13]])
  assert.deepEqual(warnings(sequence(branches(11, 12, 13)), list), [])
})

test('间接依赖满足顺序时不误报，先读后写给出反向依赖提示', () => {
  const list = [task(1, 'A', 'B'), task(2, 'X', 'Y'), task(3, 'B', 'C')]
  assert.deepEqual(warnings(sequence(branches(1, 2, 3)), list), [])
  assert.deepEqual(warnings(sequence(branches(3, 2, 1)), list), [['REVERSED', 1, 3]])
})

test('不同库同名表、表名大小写、只读同一来源及无已知生产者均不产生误报', () => {
  const list = [task(1, 'A', 'B'), task(2, 'A', 'b'), { ...task(3, 'B', 'B'), sourceId: 2, targetId: 3 }]
  assert.deepEqual(warnings(branches(1, 2, 3), list), [])
})

test('续跑排除已经成功或仅复检的节点，仍检查待执行节点之间的冲突', () => {
  const list = [task(1, 'raw', 'A'), task(2, 'raw', 'B'), task(3, 'A', 'C'),
    task(4, 'B', 'C'), task(5, 'old', 'A')]
  const flow = branches(1, 2, 3, 4)
  flow.nodes.find(n => n.taskId === 1).status = 'SUCCEEDED'
  flow.nodes.find(n => n.taskId === 2).qualityBlocked = true
  assert.deepEqual(warnings(flow, list), [['WRITE_WRITE', 3, 4]])
})

test('相同物理库的读写账号共用血缘节点和外部依赖，保留两个资产入口', () => {
  const sources = [{ id: 1, endpointKey: 'same' }, { id: 2, endpointKey: 'same' }]
  const assets = sources.map(s => ({ id: s.id, sourceId: s.id, tableName: 'B' }))
  const tasks = [task(1, 'A', 'B'), { ...task(2, 'B', 'C'), sourceId: 2 }]
  const graph = buildLineage(assets, tasks, taskSources, sources)
  assert.equal(graph.size, 3)
  const middle = [...graph.values()].find(t => t.tableName === 'B')
  assert.deepEqual([...middle.assetIds], [1, 2])
  assert.deepEqual([...middle.sourceIds], [1, 2])
  assert.equal(middle.upstream.size, 1)
  assert.equal(middle.downstream.size, 1)
  const flow = { nodes: [{ type: 'TASK', taskId: 2, id: 'b' }], edges: [] }
  assert.equal(dependencyWarnings(flow, tasks, taskSources, sources)[0].kind, 'EXTERNAL')
  assert.equal(dependencyWarnings(flow, tasks, taskSources).length, 0)
})
