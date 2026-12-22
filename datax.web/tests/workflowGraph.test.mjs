import assert from 'node:assert/strict'
import test from 'node:test'
import {
  MAX_NODES, addTask, arrange, blankGraph, connectionIssue, graphIssue, nodeTitle, removeNode, sequence,
} from '../src/workflowGraph.ts'

function fullGraph() {
  let graph = blankGraph()
  for (let id = 1; id <= MAX_NODES - 2; id++) graph = addTask(graph, id)
  return graph
}

test('忽略无效或重复的任务，不修改之前的画布', () => {
  const initial = blankGraph()
  for (const id of [-1, 0, 1.5, Number.NaN, Number.MAX_SAFE_INTEGER + 1]) {
    assert.equal(addTask(initial, id), initial)
  }
  const graph = addTask(initial, 5)
  assert.equal(addTask(graph, 5), graph)
  assert.equal(initial.nodes.length, 2)
  assert.equal(graphIssue(sequence(graph)), '')
})

test('起止节点不能绑定任务，任务节点必须有正整数编号', () => {
  const graph = sequence(addTask(blankGraph(), 1))
  for (const type of ['START', 'END', 'TASK']) {
    const nodes = graph.nodes.map(node => node.type === type ? { ...node, taskId: -1 } : node)
    assert.notEqual(graphIssue({ ...graph, nodes }), '')
  }
})

test('外部上游配置随节点移动、串联保留，禁止引用内部任务或无效时间范围', () => {
  const graph = addTask(blankGraph(), 1)
  const task = graph.nodes.find(n => n.taskId === 1)
  task.external = { taskId: 2, policy: 'RECENT', hours: 24, block: true }
  const linked = arrange(sequence(graph))
  assert.equal(graphIssue(linked), '')
  assert.deepEqual(linked.nodes.find(n => n.taskId === 1).external, task.external)
  assert.match(graphIssue(sequence(addTask(linked, 2))), /外部上游/)
  for (const hours of [0, 721, 1.1, undefined]) {
    task.external = { ...task.external, hours }
    assert.match(graphIssue(sequence(graph)), /小时/)
  }
  task.external = { taskId: 2, policy: 'SAME_DAY', block: false }
  assert.equal(graphIssue(sequence(graph)), '')
  for (const waitMinutes of [0, 1, 60]) {
    task.external = { ...task.external, waitMinutes }
    const next = arrange(sequence(graph))
    assert.equal(graphIssue(next), '')
    assert.equal(next.nodes.find(n => n.taskId === 1).external.waitMinutes, waitMinutes)
  }
  for (const waitMinutes of [-1, 61, 0.1, NaN]) {
    task.external = { ...task.external, waitMinutes }
    assert.match(graphIssue(sequence(graph)), /等待时间/)
  }
})

test('满容量的顺序串联无重叠，拒绝循环、重复连线及额外任务', () => {
  const graph = fullGraph()
  assert.equal(graph.nodes.length, MAX_NODES)
  assert.equal(addTask(graph, MAX_NODES), graph)
  const chain = sequence(graph)
  assert.equal(graphIssue(chain), '')
  assert.equal(chain.edges.length, MAX_NODES - 1)
  assert.equal(new Set(chain.nodes.map(n => n.x + ':' + n.y)).size, MAX_NODES)
  assert.match(connectionIssue(chain, { source: 't_2', target: 't_1' }), /循环/)
  assert.match(connectionIssue(chain, chain.edges[0]), /已存在/)
  assert.equal(graph.edges.length, 0)
})

test('多分支自动布局覆盖完整画布，并保留所有连线', () => {
  const graph = fullGraph()
  const edges = graph.nodes.filter(n => n.type === 'TASK').flatMap(n => [
    { source: 'start', target: n.id }, { source: n.id, target: 'end' },
  ])
  const parallel = arrange({ ...graph, edges })
  assert.equal(graphIssue(parallel), '')
  assert.equal(new Set(parallel.nodes.map(n => n.x + ':' + n.y)).size, MAX_NODES)
  assert.deepEqual(parallel.edges, edges)
})

test('删除节点同步清理依赖边，断开的工作流不可保存', () => {
  const chain = sequence(addTask(addTask(blankGraph(), 1), 2))
  assert.equal(removeNode(chain, 'start'), chain)
  const changed = removeNode(chain, 't_1')
  assert.deepEqual(changed.edges, [{ source: 't_2', target: 'end' }])
  assert.notEqual(graphIssue(changed), '')
})

test('编辑时读取任务当前名称，历史快照保留当时的名称', () => {
  const graph = addTask(blankGraph(), 5)
  const task = graph.nodes.find(n => n.type === 'TASK')
  const names = new Map([[5, '新名称']])
  assert.equal(nodeTitle(task, names), '新名称')
  assert.equal(nodeTitle({ ...task, taskName: '旧名称' }, names), '旧名称')
})
