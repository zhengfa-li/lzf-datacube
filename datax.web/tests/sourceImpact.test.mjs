import test from 'node:test'
import assert from 'node:assert/strict'
import { sourceEndpoint, confirmationKey, watermarkChoices } from '../src/sourceImpact.ts'

const address = { dbType: 'MYSQL', host: 'LocalHost', port: 3306, databaseName: 'test', schemaName: '' }

test('连接地址只比较主机、端口、数据库和适用的 PostgreSQL 模式', () => {
  const same = { ...address, host: ' localhost ', schemaName: 'ignored', username: 'changed', description: '说明' }
  assert.equal(sourceEndpoint(same), sourceEndpoint(address))
  for (const change of [{ host: 'test' }, { port: 3307 }, { databaseName: 'TEST' }]) {
    assert.notEqual(sourceEndpoint({ ...address, ...change }), sourceEndpoint(address))
  }
  const pg = { ...address, dbType: 'POSTGRESQL', port: 5432 }
  assert.equal(sourceEndpoint(pg), 'localhost:5432/test.public')
  assert.notEqual(sourceEndpoint(pg), sourceEndpoint({ ...pg, schemaName: 'other' }))
})

test('切换目标地址或关联范围后必须重新确认，无引用无需确认', () => {
  const impact = { token: 'first', assets: [], tasks: [], workflows: [] }
  assert.equal(confirmationKey(impact, 'db1'), '')
  for (const kind of ['assets', 'tasks', 'workflows']) {
    const linked = { ...impact, [kind]: [{ id: 1, name: '订单' }] }
    const key = confirmationKey(linked, 'db1')
    assert.ok(key)
    assert.notEqual(key, confirmationKey(linked, 'db2'))
    assert.notEqual(key, confirmationKey({ ...linked, token: 'second' }, 'db1'))
  }
})

test('切库需逐项选择，保留大整数原文，重设携带预览时的位点', () => {
  const numeric = { id: 7, watermark: '18446744073709551615' }
  const timed = { id: 9, watermark: '2024-04-01 15:00:00' }
  const keep = { watermarkAction: 'KEEP', watermark: numeric.watermark }
  const reset = { watermarkAction: 'RESET', watermark: '2024-03-01 00:00:00' }
  assert.deepEqual(watermarkChoices([], {}), [])
  assert.equal(watermarkChoices([numeric, timed], { 7: keep }), undefined)
  assert.equal(watermarkChoices([numeric], { 7: { ...keep, watermark: '22' } }), undefined)
  assert.equal(watermarkChoices([timed], { 9: { ...reset, watermark: ' ' } }), undefined)
  assert.deepEqual(watermarkChoices([numeric, timed], { 7: keep, 9: reset }), [
    { taskId: 7, expectedWatermark: numeric.watermark, ...keep },
    { taskId: 9, expectedWatermark: timed.watermark, ...reset },
  ])
})
