import { useEffect, useId, useLayoutEffect, useRef, useState, type PointerEvent } from 'react'
import {
  ArrowRightLeft, Check, CircleStop, GripVertical, Maximize2, Minus, Play, Plus, Trash2, X,
} from 'lucide-react'
import { taskSources } from './api'
import { useWorkspace } from './workspace'
import { statusLabel } from './ui'
import {
  NODE_HEIGHT, NODE_WIDTH, TASK_DRAG, connectionIssue, coordinate, edgeKey, nodeTitle, removeNode,
  type Edge, type FlowNode, type Graph, type NodeState, type RunState,
} from './workflowGraph'

const states = {
  ...statusLabel, WAITING: '等待中', CANCELLING: '取消中', READY: '待派发', SKIPPED: '已跳过',
}
export function FlowStatus({ status }: { status: NodeState | RunState }) {
  return <span className={'badge dot ' + status}>{states[status] ?? status}</span>
}
type Point = { x: number, y: number }
type Gesture = {
  id: string
  pointer: number
  origin: Point
  action: 'MOVE' | 'LINK'
}
interface CanvasProps {
  graph: Graph
  change?: (graph: Graph) => void
  dropTask?: (id: number, position: Point) => void
  selected?: string
  inspect?: (node: FlowNode) => void
}

function route(from: FlowNode, to: Point) {
  const x = from.x + NODE_WIDTH
  const y = from.y + NODE_HEIGHT / 2
  const tx = to.x
  const ty = to.y + NODE_HEIGHT / 2
  const start = 'M' + x + ' ' + y
  if (tx - x >= 20) {
    const mid = (x + tx) / 2
    return start + ' C' + mid + ' ' + y + ' ' + mid + ' ' + ty + ' ' + tx + ' ' + ty
  }
  const lane = Math.abs(ty - y) > NODE_HEIGHT + 32 ? (y + ty) / 2 : Math.max(y, ty) + 59
  return start + ' C' + (x + 44) + ' ' + y + ' ' + (x + 44) + ' ' + lane + ' ' + x + ' ' + lane +
    ' H' + tx + ' C' + (tx - 44) + ' ' + lane + ' ' + (tx - 44) + ' ' + ty + ' ' + tx + ' ' + ty
}

export function WorkflowCanvas({ graph, change, dropTask, selected, inspect }: CanvasProps) {
  const { tasks, notify } = useWorkspace()
  const names = new Map(tasks.map(t => [t.id, t.name]))
  const id = useId()
  const viewport = useRef<HTMLDivElement>(null)
  const plane = useRef<HTMLDivElement>(null)
  const gesture = useRef<Gesture | null>(null)
  const [moving, setMoving] = useState<FlowNode>()
  const [source, setSource] = useState('')
  const [cursor, setCursor] = useState<Point>()
  const [edgeId, setEdge] = useState('')
  const [zoom, setZoom] = useState(1)
  const nodes = graph.nodes.map(n => moving?.id === n.id ? moving : n)
  const index = new Map(nodes.map(n => [n.id, n]))
  const origin = index.get(source)
  const edge = graph.edges.find(e => edgeKey(e) === edgeId)
  const width = Math.max(730, ...nodes.map(n => n.x + NODE_WIDTH + 55))
  const height = Math.max(345, ...nodes.map(n => n.y + NODE_HEIGHT + 88))
  const [initialSize] = useState({ width, height })
  const active = graph.nodes.find(n => n.id === selected)
  const activeX = active?.x
  const activeY = active?.y

  // 初次打开时展示完整的小型流程。大图保留可读字号，拖动时不自动改变比例。
  useLayoutEffect(() => {
    const box = viewport.current
    if (!box) return
    const scale = Math.min((box.clientWidth - 2) / initialSize.width, (box.clientHeight - 2) / initialSize.height)
    setZoom(Math.max(.68, Math.min(1, scale)))
  }, [initialSize])

  useEffect(() => {
    if (activeX == null || activeY == null || !viewport.current) return
    const box = viewport.current
    const left = (activeX + NODE_WIDTH / 2) * zoom - box.clientWidth / 2
    const top = (activeY + NODE_HEIGHT / 2) * zoom - box.clientHeight / 2
    box.scrollTo({ left, top, behavior: 'smooth' })
  }, [selected, activeX, activeY, zoom])

  function point(e: { clientX: number, clientY: number }) {
    const rect = plane.current!.getBoundingClientRect()
    return { x: (e.clientX - rect.left) / zoom, y: (e.clientY - rect.top) / zoom }
  }
  function clear() {
    gesture.current = null
    setCursor(undefined)
    setSource('')
    setMoving(undefined)
    setEdge('')
  }
  function connect(target: string) {
    if (!change || !origin) return
    const next = { source, target }
    const problem = connectionIssue(graph, next)
    if (problem) notify(problem, true)
    else change({ ...graph, edges: [...graph.edges, next] })
    clear()
  }
  function removeEdge() {
    change?.({ ...graph, edges: graph.edges.filter(e => edgeKey(e) !== edgeId) })
    clear()
  }
  function moveNode(node: FlowNode) {
    const previous = graph.nodes.find(n => n.id === node.id)
    if (!previous || (node.x === previous.x && node.y === previous.y)) return
    change?.({ ...graph, nodes: graph.nodes.map(n => n.id === node.id ? node : n) })
  }
  function start(e: PointerEvent<HTMLButtonElement>, node: FlowNode, action: Gesture['action']) {
    if (!change || e.button !== 0 || !e.isPrimary || (action === 'MOVE' && origin)) return
    e.currentTarget.setPointerCapture(e.pointerId)
    gesture.current = { id: node.id, pointer: e.pointerId, origin: point(e), action }
    setEdge('')
    if (action === 'LINK') setSource(node.id)
  }
  function draggedNode(g: Gesture, pos: Point) {
    const node = graph.nodes.find(n => n.id === g.id)
    if (!node) return undefined
    return {
      ...node,
      x: coordinate(node.x + pos.x - g.origin.x),
      y: coordinate(node.y + pos.y - g.origin.y),
    }
  }
  function drag(e: PointerEvent<HTMLDivElement>) {
    const g = gesture.current
    if (!g || g.pointer !== e.pointerId) return
    if (g.action === 'LINK') setCursor(point(e))
    else setMoving(draggedNode(g, point(e)))
  }
  function finish(e: PointerEvent<HTMLDivElement>) {
    const g = gesture.current
    if (!g || g.pointer !== e.pointerId) return
    gesture.current = null
    if (g.action === 'MOVE') {
      // 快速拖动时最后一次 pointermove 可能尚未渲染，使用释放位置提交。
      const node = draggedNode(g, point(e))
      if (node) moveNode(node)
      setMoving(undefined)
    } else {
      const pos = point(e)
      const target = nodes.find(n => n.id !== g.id &&
        pos.x >= n.x - 16 && pos.x <= n.x + NODE_WIDTH &&
        pos.y >= n.y - 8 && pos.y <= n.y + NODE_HEIGHT + 8)
      if (target) connect(target.id)
      setCursor(undefined)
    }
  }
  function fit() {
    const box = viewport.current!
    setZoom(Math.min(1, box.clientWidth / width, box.clientHeight / height))
    box.scrollTo(0, 0)
  }
  function title(nodeId: string) {
    const node = index.get(nodeId)
    return node ? nodeTitle(node, names) : nodeId
  }
  function selectEdge(e: Edge) {
    setSource('')
    setEdge(edgeKey(e))
  }
  return <div className="wf-canvas" onKeyDown={e => {
    if (e.key === 'Escape') clear()
    if (e.key === 'Delete' && edge) removeEdge()
  }}>
    <div className="wf-canvas-bar">
      <div className="wf-hints" aria-live="polite">
        {origin ? <>
          <span>从「{title(source)}」连向目标节点</span>
          <button className="link" onClick={clear}>取消连线</button>
        </> : edge ? <>
          <span>{title(edge.source)} → {title(edge.target)}</span>
          <button className="link danger" onClick={removeEdge}><Trash2 size={14} />删除连线</button>
        </> : change ? <span>拖动节点定位，连接右侧和左侧圆点。选中连线可删除。</span> :
          <span>选择节点查看执行详情</span>}
      </div>
      <div className="wf-zoom">
        <button className="icon" aria-label="缩小" disabled={zoom <= .3} onClick={() => setZoom(z => Math.max(.3, z - .15))}><Minus size={15} /></button>
        <button className="wf-scale" title="恢复原始大小" onClick={() => setZoom(1)}>{Math.round(zoom * 100)}%</button>
        <button className="icon" aria-label="放大" disabled={zoom >= 1.6} onClick={() => setZoom(z => Math.min(1.6, z + .15))}><Plus size={15} /></button>
        <button className="icon" aria-label="适应画布" title="适应画布" onClick={fit}><Maximize2 size={15} /></button>
      </div>
    </div>
    <div className="wf-scroll" ref={viewport} onDragOver={e => {
      if (dropTask && e.dataTransfer.types.includes(TASK_DRAG)) {
        e.preventDefault()
        e.dataTransfer.dropEffect = 'copy'
      }
    }} onDrop={e => {
      const taskId = Number(e.dataTransfer.getData(TASK_DRAG))
      if (!taskId || !dropTask) return
      e.preventDefault()
      const pos = point(e)
      dropTask(taskId, { x: pos.x - NODE_WIDTH / 2, y: pos.y - NODE_HEIGHT / 2 })
      clear()
    }} onPointerDown={e => {
      if (!(e.target as Element).closest('.wf-node,.wf-wire')) clear()
    }}>
      <div className="wf-extent" style={{ width: width * zoom, height: height * zoom }}>
        <div ref={plane} className="wf-plane" style={{ width, height, transform: 'scale(' + zoom + ')' }}
          onPointerMove={drag} onPointerUp={finish} onPointerCancel={clear}>
          <svg className="wf-connections" width={width} height={height}>
            <defs>
              {['#8196b5', '#235fe3', '#17996d'].map((color, i) =>
                <marker key={color} id={id + i} markerWidth="10" markerHeight="8" refX="9" refY="4" orient="auto" markerUnits="userSpaceOnUse">
                  <path d="M0 0L9 4L0 8Z" fill={color} />
                </marker>)}
            </defs>
            {graph.edges.map(e => {
              const from = index.get(e.source)
              const to = index.get(e.target)
              if (!from || !to) return null
              const path = route(from, { ...to, x: to.x - (change ? 8 : 3) })
              const key = edgeKey(e)
              const current = edgeId === key
              const state = current ? 1 : from.status === 'SUCCEEDED' ? 2 : 0
              return <g key={key} className={'wf-wire' + (change ? ' editable' : '')} tabIndex={change ? 0 : undefined}
                role={change ? 'button' : undefined} aria-label={title(e.source) + ' → ' + title(e.target)}
                onClick={() => change && selectEdge(e)}
                onKeyDown={event => {
                  if (change && (event.key === 'Enter' || event.key === ' ')) {
                    event.preventDefault()
                    selectEdge(e)
                  }
                }}>
                <path d={path} fill="none" stroke="transparent" strokeWidth={16} />
                <path className="wf-stroke" d={path} fill="none" stroke={['#8196b5', '#235fe3', '#17996d'][state]}
                  strokeWidth={current ? 3 : 2} markerEnd={'url(#' + id + state + ')'} />
              </g>
            })}
            {origin && cursor && <path d={route(origin, { x: cursor.x, y: cursor.y - NODE_HEIGHT / 2 })}
              stroke="#235fe3" strokeDasharray="5 5" strokeWidth={2} fill="none" pointerEvents="none" />}
          </svg>
          {nodes.map(n => {
            const task = tasks.find(t => t.id === n.taskId)
            const Icon = n.type === 'START' ? Play : n.type === 'END' ? CircleStop : ArrowRightLeft
            const label = title(n.id)
            const hint = task ? taskSources(task).join('、') + ' → ' + task.targetTable
              : n.type === 'TASK' ? '任务已移除' : n.type === 'START' ? '流程入口' : '流程出口'
            const chosen = origin?.id === n.id || moving?.id === n.id || selected === n.id
            return <div key={n.id} className={'wf-node wf-' + n.type + (chosen ? ' is-active' : '')}
              style={{ left: n.x, top: n.y, width: NODE_WIDTH, height: NODE_HEIGHT }}>
              {change && n.type !== 'START' && <button className={'wf-port in' + (origin ? ' ready' : '')}
                title="连接上游" aria-label={'连接到' + label} onClick={() => origin ? connect(n.id) : notify('请先点击上游节点右侧的圆点')} />}
              <button className={'wf-node-body' + (change ? ' editable' : '')} title={label + ' · ' + (n.message || hint)}
                onPointerDown={e => start(e, n, 'MOVE')}
                onClick={() => {
                  if (origin) connect(n.id)
                  else inspect?.(n)
                }} onKeyDown={e => {
                  if (!change || edge) return
                  if (e.key === 'Delete' && n.type === 'TASK') {
                    change(removeNode(graph, n.id))
                    clear()
                  }
                  if (e.key.startsWith('Arrow')) {
                    e.preventDefault()
                    const step = e.shiftKey ? 40 : 8
                    const dx = e.key === 'ArrowRight' ? step : e.key === 'ArrowLeft' ? -step : 0
                    const dy = e.key === 'ArrowDown' ? step : e.key === 'ArrowUp' ? -step : 0
                    moveNode({ ...n, x: coordinate(n.x + dx), y: coordinate(n.y + dy) })
                  }
                }}>
                <span className="wf-node-icon"><Icon size={16} /></span>
                <span className="wf-node-label"><strong>{label}</strong>
                  {n.externalDeadline ? <span className="badge dot WAITING">等待外部上游</span>
                    : n.qualityBlocked ? <span className="badge dot FAILED">强规则阻断</span>
                    : n.status ? <FlowStatus status={n.status} /> : <small>{hint}</small>}</span>
                {change && <GripVertical size={14} />}
              </button>
              {change && n.type !== 'END' && <button className="wf-port out" title="连接下游" aria-label={'从' + label + '连出'}
                onPointerDown={e => start(e, n, 'LINK')} onClick={e => {
                  if (e.detail === 0) { setSource(n.id); setEdge('') }
                }} />}
              {change && n.type === 'TASK' && <button className="wf-remove" aria-label={'移除' + label} title="移除节点"
                onClick={() => { change(removeNode(graph, n.id)); clear() }}><X size={12} /></button>}
              {origin?.id === n.id && <Check className="wf-connecting" size={13} />}
            </div>
          })}
        </div>
      </div>
    </div>
  </div>
}
