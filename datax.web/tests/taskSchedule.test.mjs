import { test } from 'node:test'
import assert from 'node:assert/strict'
import { businessYesterday, dayCount, validTime, timeValue, canBackfill, timeType, integerType, singleIntegerKey } from '../src/taskSchedule.ts'

test('offer only a single unquoted integer primary key for partitioned reads', () => {
  const id = { name: 'id', type: 'bigint unsigned', primaryKey: true }
  const tag = { name: 'tag', type: 'varchar(80)', primaryKey: false }
  assert.equal(singleIntegerKey([tag, id], false), 'id')
  assert.equal(singleIntegerKey([{ ...id, name: 'OrderId' }], false), 'OrderId')
  assert.equal(singleIntegerKey([{ ...id, type: 'integer' }], true), 'id')
  assert.equal(singleIntegerKey([{ ...id, name: 'OrderId' }], true), '')
  assert.equal(singleIntegerKey([{ ...id, type: 'interval' }], true), '')
  assert.equal(singleIntegerKey([id, { ...tag, primaryKey: true }], false), '')
  assert.equal(singleIntegerKey([{ ...tag, primaryKey: true }], true), '')
  assert.equal(singleIntegerKey([{ ...id, name: 'id + 1' }], false), '')
  assert.equal(singleIntegerKey([tag], false), '')
})

test('UTC+8 business day boundaries and inclusive ranges', () => {
  assert.equal(businessYesterday(Date.parse('2024-03-01T15:59:59Z')), '2024-02-29')
  assert.equal(businessYesterday(Date.parse('2024-03-01T16:00:00Z')), '2024-03-01')
  assert.equal(dayCount('2025-01-01', '2025-01-31'), 31)
  assert.equal(dayCount('2025-01-01', '2025-01-01'), 1)
  assert.equal(dayCount('2025-01-01', '2024-12-31'), 0)
  assert.equal(dayCount('2025-02-29', '2025-03-01'), 0)
})

test('timestamp input normalized to exact local seconds, dates require midnight', () => {
  assert.equal(timeValue('2025-01-02T03:04'), '2025-01-02 03:04:00')
  assert.equal(validTime('2025-01-02 00:00:00', true), true)
  assert.equal(validTime('2025-01-02 01:01:01', true), false)
  assert.equal(validTime('2025-01-02 23:59:59', false), true)
  assert.equal(validTime('2025-01-02 24:00:00', false), false)
  assert.equal(validTime('2025-02-29 20:20:20', false), false)
  assert.equal(timeType('datetime(6)'), true)
  assert.equal(integerType('int8'), true)
  assert.equal(integerType('interval'), false)
})

test('backfill requires upsert plus bounded time or a dated SQL query', () => {
  const task = { writeMode: 'update', mappingMode: 'SQL', syncMode: 'FULL' }
  for (const key of ['bizdate', 'today', 'month_start', 'next_day']) {
    assert.equal(canBackfill({ ...task, querySql: 'SELECT ${' + key + '}' }), true)
  }
  assert.equal(canBackfill({ ...task, querySql: 'SELECT 1' }), false)
  assert.equal(canBackfill({ ...task, mappingMode: 'FIELD', syncMode: 'TIME' }), true)
  assert.equal(canBackfill({ ...task, writeMode: 'insert', syncMode: 'TIME' }), false)
})
