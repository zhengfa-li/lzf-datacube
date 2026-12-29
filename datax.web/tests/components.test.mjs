import { after, test } from 'node:test'
import assert from 'node:assert/strict'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { createServer } from 'vite'

// 仅用 Vite 加载实际的 TSX 组件，不监听端口。静态渲染不执行轮询或访问后端。
const vite = await createServer({
  configFile: false,
  server: { middlewareMode: true, hmr: false, ws: false, watch: null },
  optimizeDeps: { noDiscovery: true },
})
after(() => vite.close())
const { Context, labels } = await vite.ssrLoadModule('/src/workspace.ts')
const { Breadcrumb, Navigation, WorkspaceSwitcher } = await vite.ssrLoadModule('/src/Navigation.tsx')
const { RunTable, TaskEditor, Tasks } = await vite.ssrLoadModule('/src/tasks.tsx')
const { Home } = await vite.ssrLoadModule('/src/Home.tsx')
const { Projects, Schema } = await vite.ssrLoadModule('/src/catalog.tsx')

const task = {
  id: 2, projectId: 8, name: '订单', configVersion: 9, enabled: true, cron: '0 9 17 * * MON',
  sourceId: 11, targetId: 12, sourceTable: 'orders', targetTable: 'new_orders',
  mappingMode: 'FIELD', syncMode: 'INCREMENTAL', watermark: '198865', watermarkColumn: 'id',
  writeMode: 'update', mappings: [{ source: 'id', target: 'id' }],
}

function render(Component, props, state = {}) {
  const value = {
    projectId: task.projectId, tasks: [task], projects: [], sources: [], assets: [], layers: [],
    latestRuns: [], latestRunsReady: true, ...state,
  }
  return renderToStaticMarkup(createElement(Context.Provider, { value }, createElement(Component, props)))
}

test('工作空间与其他菜单同级，概览归属列表，侧栏没有额外的切换或新建控件', () => {
  const project = { id: 8, name: '订单分析' }
  const state = { projects: [project], project }
  for (const page of Object.keys(labels)) {
    const html = render(Navigation, { page }, state)
    const label = page === 'overview' ? '工作空间' : labels[page]
    assert.equal(html.match(/aria-current="page"/g)?.length, 1)
    assert.ok(html.match(/aria-current="page"[^>]*>(.*?)<\/button>/)?.[1].endsWith(label))
    assert.equal(html.split('>' + label + '</button>').length, 2)
    assert.doesNotMatch(html, /<select|新建工作空间|订单分析|概览|项目管理/)
  }
  const menu = render(Navigation, { page: 'tasks' }, state).replace(/<[^>]+>/g, '')
  assert.equal(menu, '运行总览工作空间数据集成数据源同步任务工作流任务运维运行记录运维中心数据资产数据目录数据血缘数据分层')
})

test('顶栏控制当前工作空间，列表为每个工作空间提供概览入口', () => {
  const projects = [{ id: 7, name: '库存' }, { id: 8, name: '订单' }]
  const state = { projects, project: projects[1] }
  const selector = render(WorkspaceSwitcher, { loading: false }, state)
  assert.match(selector, /切换工作空间.*库存.*selected="">订单/)
  const list = render(Projects, {}, state)
  assert.match(list, /工作空间名称/)
  assert.equal(list.match(/当前工作空间/g)?.length, 1)
  assert.equal(list.match(/>概览<\/button>/g)?.length, 2)
})

test('无工作空间时只显示全局菜单，顶栏切换器区分加载中与暂无数据', () => {
  const html = render(Navigation, { page: 'home' }, { projectId: 0 })
  assert.match(html, /运行总览.*工作空间/)
  assert.doesNotMatch(html, /同步任务|数据目录|运行记录/)
  assert.match(render(WorkspaceSwitcher, { loading: false }), /disabled.*暂无工作空间/)
  assert.match(render(WorkspaceSwitcher, { loading: true }), /disabled.*加载中/)
})

test('面包屑提供分组与菜单的返回入口，工作流子页保留列表按钮', () => {
  const text = page => render(Breadcrumb, { page }).replace(/<[^>]+>/g, '')
  assert.equal(text('home'), '工作台运行总览')
  assert.equal(text('projects'), '工作台工作空间')
  assert.equal(text('overview'), '工作空间概览')
  assert.equal(text('workflows'), '数据集成工作流')
  assert.equal(text('runs'), '任务运维运行记录')
  assert.equal(text('assets'), '数据资产数据目录')
  assert.equal(text('lineage'), '数据资产数据血缘')
  for (const detail of ['新建工作流', '编辑工作流', '运行历史']) {
    const html = render(Breadcrumb, { page: 'workflows', detail })
    assert.match(html, />数据集成<\/button>.*>工作流<\/button>/)
    assert.equal(html.match(/aria-current="page"/g)?.length, 1)
    assert.ok(html.includes('aria-current="page">' + detail))
  }
})

test('首页无工作空间可直接创建，有工作空间时独立显示全部工作空间选项', () => {
  const empty = render(Home, { version: 1 }, { projectId: 0, tasks: [] })
  assert.match(empty, /新建工作空间/)
  assert.doesNotMatch(empty, /首页工作空间筛选/)
  const projects = [{ id: 8, name: '订单' }, { id: 9, name: '库存' }]
  const home = render(Home, { version: 1 }, { projects })
  assert.match(home, /首页工作空间筛选.*全部工作空间.*订单.*库存/)
  assert.match(home, /运维告警/)
})

test('编辑任务保留原计划和位点，复制任务时重置二者', () => {
  const edit = render(TaskEditor, { panel: { kind: 'tasks', item: task } })
  const copy = render(TaskEditor, { panel: { kind: 'tasks', copy: task } })
  assert.match(copy, /订单 · 副本/)
  for (const value of [task.watermark, task.cron]) {
    assert.ok(edit.includes(value))
    assert.ok(!copy.includes(value))
  }
})

test('表详情与血缘图一致，汇总同一物理库不同账号的读写任务，隔离不同库和大小写', () => {
  const source = { id: 11, name: '只读', endpointKey: 'shop' }
  const sources = [source, { id: 12, endpointKey: 'shop' }, { id: 13, endpointKey: 'other' }, { id: 14 }]
  const tasks = [
    task,
    { ...task, id: 3, sourceId: 13, targetId: 12, targetTable: 'orders' },
    { ...task, id: 4, sourceId: 12, mappingMode: 'SQL', sourceTables: ['users', 'orders'] },
    { ...task, id: 5, sourceId: 13 },
    { ...task, id: 6, sourceId: 12, sourceTable: 'Orders' },
    { ...task, id: 7, sourceId: 14 },
  ]
  const panel = { kind: 'schema', source, table: 'orders' }
  assert.match(render(Schema, { panel }, { sources, tasks }), /数据血缘（3）/)
  const legacy = sources.map(({ id }) => ({ id }))
  assert.match(render(Schema, { panel }, { sources: legacy, tasks }), /数据血缘（1）/)
})

test('运行记录在检测结束前禁止重跑，定义归档后仍能查看日志', () => {
  const pending = {
    id: 3, taskId: task.id, projectId: task.projectId, taskName: task.name,
    triggerType: 'MANUAL', status: 'SUCCEEDED', qualityPending: true,
  }
  assert.match(render(Tasks, {}, { latestRuns: [pending] }), /质量检测中/)
  const checking = render(RunTable, { rows: [pending] })
  assert.match(checking, /质量检测中/)
  assert.doesNotMatch(checking, /按当前配置运行|复检强规则/)
  const rows = [{ ...pending, qualityPending: false, qualityStatus: 'BLOCKED' }]
  const current = render(RunTable, { rows })
  assert.match(current, /按当前配置运行/)
  assert.match(current, /复检强规则/)
  const archived = render(RunTable, { rows }, { tasks: [] })
  assert.doesNotMatch(archived, /按当前配置运行|复检强规则/)
  assert.match(archived, /查看日志/)
})
