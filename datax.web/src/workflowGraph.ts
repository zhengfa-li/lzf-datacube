export type NodeState = 'WAITING' | 'READY' | 'QUEUED' | 'RUNNING' | 'RETRY_WAIT' | 'CANCELLED' | 'FAILED' | 'SUCCEEDED' | 'SKIPPED'
export type RunState = 'RUNNING' | 'CANCELLING' | 'CANCELLED' | 'FAILED' | 'SUCCEEDED'

export interface External {
  taskId: number
  policy: 'SAME_DAY' | 'RECENT'
  hours?: number
  block: boolean
  waitMinutes?: number
}

export interface FlowNode {
  id: string
  type: 'START' | 'TASK' | 'END'
  x: number
  y: number
  taskId?: number
  external?: External
  externalDeadline?: number
  taskName?: string
  runId?: number
  status?: NodeState
  qualityBlocked?: boolean
  message?: string
}
export interface Edge {
  source: string
  target: string
}
export interface Graph {
  nodes: FlowNode[]
  edges: Edge[]
}
export interface Workflow extends Graph {
  id: number
  projectId: number
  configVersion: number
  name: string
  description: string
  cron: string
  enabled: boolean
  nextRunTime?: string
}
export interface WorkflowRun extends Graph {
  id: number
  projectId: number
  workflowId: number
  workflowName: string
  status: RunState
  triggerType: 'MANUAL' | 'CRON' | 'BACKFILL' | 'RESUME' | 'RECHECK'
  configVersion?: number | null
  plannedTime?: string | null
  resumeOfId?: number
  businessDate?: string
  backfillId?: number
  startTime: string
  endTime?: string
  message?: string
}
export type WorkflowRunSummary = Pick<WorkflowRun, 'workflowId' | 'status' | 'startTime'>

export const TASK_DRAG = 'application/x-datax-task'
export const NODE_WIDTH = 168
export const NODE_HEIGHT = 66
export const MAX_NODES = 64
const MAX_EDGES = 512
export const coordinate = (value: number) => Math.min(10000, Math.max(0, Math.round(value)))
export const edgeKey = (edge: Edge) => edge.source + ':' + edge.target

export function nodeTitle(node: FlowNode, names: ReadonlyMap<number, string>) {
  if (node.type !== 'TASK') return node.type === 'START' ? '开始' : '结束'
  if (!node.taskId) return '未绑定任务'
  return node.taskName || names.get(node.taskId) || '任务 #' + node.taskId
}

export function blankGraph(): Graph {
  return {
    nodes: [
      { id: 'start', type: 'START', x: 40, y: 140 },
      { id: 'end', type: 'END', x: 520, y: 140 },
    ],
    edges: [],
  }
}

export function addTask(graph: Graph, taskId: number, position?: { x: number, y: number }): Graph {
  const { nodes } = graph
  if (!Number.isSafeInteger(taskId) || taskId <= 0) return graph
  if (nodes.length >= MAX_NODES || nodes.some(n => n.taskId === taskId)) return graph
  let id = 't_' + taskId
  let suffix = 0
  while (nodes.some(n => n.id === id)) {
    suffix++
    id = 't_' + taskId + '_' + suffix
  }
  // 点击添加时优先放入首个空位，拖放时保留用户指定的位置。
  let index = 0
  let x = position?.x ?? 280
  let y = position?.y ?? 140
  if (!position) {
    while (nodes.some(n => Math.abs(n.x - x) < NODE_WIDTH + 8 && Math.abs(n.y - y) < NODE_HEIGHT + 12)) {
      index++
      x = 280 + 240 * Math.floor(index / 8)
      y = 140 + 116 * (index % 8)
    }
  }
  return { ...graph, nodes: [...nodes, { id, type: 'TASK', taskId, x: coordinate(x), y: coordinate(y) }] }
}

export function removeNode(graph: Graph, id: string): Graph {
  if (!graph.nodes.some(n => n.id === id && n.type === 'TASK')) return graph
  return {
    nodes: graph.nodes.filter(n => n.id !== id),
    edges: graph.edges.filter(e => e.source !== id && e.target !== id),
  }
}

// 按最长依赖链计算列号，分支汇合的任务排在全部前置节点之后。
function depths(graph: Graph) {
  const incoming = new Map(graph.nodes.map(n => [n.id, 0]))
  const outgoing = new Map(graph.nodes.map(n => [n.id, [] as string[]]))
  for (const edge of graph.edges) {
    if (!incoming.has(edge.target) || !outgoing.has(edge.source)) return null
    outgoing.get(edge.source)!.push(edge.target)
    incoming.set(edge.target, incoming.get(edge.target)! + 1)
  }
  const rank = new Map<string, number>()
  const queue = graph.nodes.filter(n => !incoming.get(n.id)).map(n => n.id)
  for (const id of queue) {
    const depth = rank.get(id) ?? 0
    rank.set(id, depth)
    for (const next of outgoing.get(id)!) {
      rank.set(next, Math.max(depth + 1, rank.get(next) ?? 0))
      const remain = incoming.get(next)! - 1
      incoming.set(next, remain)
      if (remain === 0) queue.push(next)
    }
  }
  return queue.length === graph.nodes.length ? rank : null
}

export function connectionIssue(graph: Graph, edge: Edge): string {
  if (graph.edges.length >= MAX_EDGES) return '工作流最多包含 ' + MAX_EDGES + ' 条连线'
  const source = graph.nodes.find(n => n.id === edge.source)
  const target = graph.nodes.find(n => n.id === edge.target)
  if (!source || !target) return '请选择两个有效的节点'
  if (source.id === target.id) return '节点不能连接到自身'
  if (source.type === 'END' || target.type === 'START') return '开始节点只可连出，结束节点只可连入'
  if (graph.edges.some(e => edgeKey(e) === edgeKey(edge))) return '这条连线已存在'
  return depths({ ...graph, edges: [...graph.edges, edge] }) ? '' : '这条连线会形成循环依赖'
}

export function graphIssue(graph: Graph): string {
  const { nodes, edges } = graph
  if (nodes.length > MAX_NODES) return '工作流最多包含 ' + MAX_NODES + ' 个节点'
  if (edges.length > MAX_EDGES) return '工作流最多包含 ' + MAX_EDGES + ' 条连线'
  const tasks = nodes.filter(n => n.type === 'TASK')
  if (!tasks.length) return '请从任务面板添加至少一个同步任务'
  if (nodes.filter(n => n.type === 'START').length !== 1 || nodes.filter(n => n.type === 'END').length !== 1) {
    return '工作流需要一个开始和一个结束节点'
  }
  if (new Set(nodes.map(n => n.id)).size !== nodes.length ||
      nodes.some(n => !/^[A-Za-z0-9_-]{1,64}$/.test(n.id) || n.x !== coordinate(n.x) || n.y !== coordinate(n.y))) {
    return '节点标识或位置无效，请检查画布'
  }
  if (nodes.some(n => n.type !== 'TASK' && (n.taskId != null || n.external))) return '开始和结束节点不能绑定任务'
  if (tasks.some(n => !Number.isSafeInteger(n.taskId) || (n.taskId ?? 0) <= 0) ||
      new Set(tasks.map(n => n.taskId)).size !== tasks.length) return '同步任务缺失或重复'
  for (const { external } of tasks) {
    if (!external) continue
    if (!Number.isSafeInteger(external.taskId) || external.taskId <= 0 || tasks.some(n => n.taskId === external.taskId)) {
      return '外部上游必须是当前工作流之外的任务，请重新选择'
    }
    const { policy, hours, waitMinutes = 0 } = external
    if (!Number.isInteger(waitMinutes) || waitMinutes < 0 || waitMinutes > 60) {
      return '外部上游等待时间须为 0 至 60 的整数分钟'
    }
    if (!(policy === 'SAME_DAY' && hours == null) &&
        !(policy === 'RECENT' && hours && Number.isInteger(hours) && hours > 0 && hours <= 720)) {
      return '外部上游请选择同业务日或最近 1 至 720 小时'
    }
  }
  if (new Set(edges.map(edgeKey)).size !== edges.length) return '存在重复连线'
  if (!depths(graph)) return '存在循环依赖或无效连线'
  const sources = new Set(edges.map(e => e.source))
  const targets = new Set(edges.map(e => e.target))
  // 单起点、单终点且无环，每个任务都有入边和出边即可保证所有任务处于完整路径。
  if (nodes.some(n => sources.has(n.id) !== (n.type !== 'END') || targets.has(n.id) !== (n.type !== 'START'))) {
    return '请连接全部节点，确保每个任务都能从开始走到结束'
  }
  return ''
}

export function arrange(graph: Graph): Graph {
  const rank = depths(graph)
  if (!rank) return graph
  const tasks = graph.nodes.filter(n => n.type === 'TASK')
  const last = Math.max(0, ...tasks.map(n => Math.max(1, rank.get(n.id) ?? 0))) + 1
  const columns = new Map<number, string[]>()
  for (const node of graph.nodes) {
    const column = node.type === 'START' ? 0 : node.type === 'END' ? last : Math.max(1, rank.get(node.id) ?? 0)
    rank.set(node.id, column)
    const existing = columns.get(column) || []
    columns.set(column, [...existing, node.id])
  }
  // 超长链按 32 列换行，64 节点的极端布局也在坐标上限内。
  const bandHeight = (band: number) => Math.max(1, ...Array.from(columns, ([column, ids]) =>
    Math.floor(column / 32) === band ? ids.length : 0))
  const firstHeight = bandHeight(0)
  const nodes = graph.nodes.map(node => {
    const column = rank.get(node.id)!
    const ids = columns.get(column)!
    const band = Math.floor(column / 32)
    const height = bandHeight(band)
    const row = (height - ids.length) / 2 + ids.indexOf(node.id)
    const top = band ? 60 + (firstHeight + 1) * 118 : height < 3 ? 140 - (height - 1) * 59 : 60
    return { ...node, x: 40 + (column % 32) * 240, y: top + row * 118 }
  })
  return { ...graph, nodes }
}

export function sequence(graph: Graph): Graph {
  const order = ['START', 'TASK', 'END'].flatMap(type => graph.nodes.filter(n => n.type === type))
  const edges: Edge[] = []
  let previous: FlowNode | undefined
  for (const node of order) {
    if (previous) edges.push({ source: previous.id, target: node.id })
    previous = node
  }
  return arrange({ ...graph, edges })
}
