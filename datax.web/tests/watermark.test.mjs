import { test } from 'node:test'
import assert from 'node:assert/strict'
import { changedRange, previousRange, watermarkUpdate } from '../src/watermark.ts'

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

test('同范围仅用户修改起点时重置，普通保存不发送旧位点校验值', () => {
  const current = { ...task, watermark: '98765432101234567890' }
  assert.deepEqual(watermarkUpdate(undefined, '5'), {})
  assert.deepEqual(watermarkUpdate({ ...current, syncMode: 'FULL' }, '5'), {})
  assert.deepEqual(watermarkUpdate(current), {})
  assert.deepEqual(watermarkUpdate(current, current.watermark), {})
  assert.deepEqual(watermarkUpdate(current, ' ' + current.watermark + ' '), {})
  assert.deepEqual(watermarkUpdate(current, '0'), { watermarkAction: 'RESET', expectedWatermark: current.watermark })
  const timed = { syncMode: 'TIME', watermark: '2026-03-01 00:00:00' }
  assert.deepEqual(watermarkUpdate(timed, timed.watermark), {})
  assert.deepEqual(watermarkUpdate(timed, '2026-02-01 00:00:00'), { watermarkAction: 'RESET', expectedWatermark: timed.watermark })
})

test('范围变更时显式保留或重置均校验原位点，即使新旧值相同', () => {
  const current = { ...task, watermark: '100' }
  for (const watermarkAction of ['KEEP', 'RESET']) {
    assert.deepEqual(watermarkUpdate(current, '100', { watermarkAction, watermark: '100' }),
      { watermarkAction, expectedWatermark: '100' })
  }
})
