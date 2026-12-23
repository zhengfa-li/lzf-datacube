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
const { Context } = await vite.ssrLoadModule('/src/workspace.ts')
const { RunTable, TaskEditor, Tasks } = await vite.ssrLoadModule('/src/tasks.tsx')
const { Home } = await vite.ssrLoadModule('/src/Home.tsx')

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

test('首页无项目可直接创建，有项目时独立显示全部项目选项', () => {
  const empty = render(Home, { version: 1 }, { projectId: 0, tasks: [] })
  assert.match(empty, /新建项目/)
  assert.doesNotMatch(empty, /首页项目筛选/)
  const projects = [{ id: 8, name: '订单项目' }, { id: 9, name: '库存项目' }]
  const home = render(Home, { version: 1 }, { projects })
  assert.match(home, /全部项目.*订单项目.*库存项目/)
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
