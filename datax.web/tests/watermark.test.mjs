import { test } from 'node:test'
import assert from 'node:assert/strict'
import { changedRange, previousRange } from '../src/watermark.ts'

const task = { syncMode: 'INCREMENTAL', sourceId: 1, targetId: 2,
  sourceTable: 'orders', targetTable: 'ods_orders', watermarkColumn: 'id' }

test('只有增量模式、来源、目标或位点字段变化才提示重新选择位点', () => {
  for (const change of [{ sourceId: 2 }, { targetId: 3 }, { sourceTable: 'orders_2' },
    { targetTable: 'ODS_ORDERS' }, { watermarkColumn: 'seq' }, { syncMode: 'TIME' }]) {
    assert.equal(changedRange(task, { ...task, ...change }), true)
  }
  assert.equal(changedRange(task, { ...task, watermark: '0', description: '修改' }), false)
  assert.equal(changedRange(task, { ...task, syncMode: 'FULL' }), false)
  assert.equal(changedRange({ ...task, syncMode: 'FULL' }, task), false)
})

test('回滚核对选中版本的原始范围，不误取右侧版本', () => {
  const rows = Object.entries(task).map(([field, from]) => ({ field, from, to: null }))
  assert.deepEqual(previousRange(rows), task)
  assert.equal(previousRange([]), undefined)
})
