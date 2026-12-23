import { test } from 'node:test'
import assert from 'node:assert/strict'
import { businessYesterday, dayCount, validTime, timeValue, canBackfill, timeType, integerType, singleIntegerKey,
  copyName, retrySummary, scheduleSelection, waitUntil } from '../src/taskSchedule.ts'

test('copy names are unique within the project and fit the task name limit', () => {
  assert.equal(copyName('导入', [{ name: '导入 · 副本' }]), '导入 · 副本 2')
  assert.equal(copyName('a'.repeat(80), []).length, 80)
  assert.equal(copyName('a'.repeat(74) + '📊', []), 'a'.repeat(74) + ' · 副本')
})

test('选中前 50 个与手动勾选其他 50 个任务可区分', () => {
  const rows = Array.from({ length: 51 }, (_, i) => ({ id: i + 1, projectId: 8 }))
  const { first, all } = scheduleSelection(rows, rows.slice(1), 8)
  assert.equal(all, false)
  assert.deepEqual(first, rows.slice(0, 50))
  assert.equal(scheduleSelection(rows, first, 8).all, true)
  assert.equal(scheduleSelection([], first, 8).all, false)
})

test('批量启停不含其他项目或隐藏的选择，刷新后仍提交勾选时的版本', () => {
  const selected = [{ id: 1, projectId: 8, configVersion: 2 }, { id: 2, projectId: 8 }, { id: 3, projectId: 9 }]
  const rows = [{ id: 1, projectId: 8, configVersion: 3 }, { id: 3, projectId: 8 }]
  assert.deepEqual(scheduleSelection(rows, selected, 8).targets, [selected[0]])
})

test('distinguishes retry waits from completed attempts', () => {
  assert.equal(retrySummary({ status: 'RETRY_WAIT', attempt: 1, nextRetryTime: '2026-12-12T10:20:00' }),
    '第 1 次重试 · 2026-12-12 10:20:00')
  assert.equal(retrySummary({ status: 'RUNNING', attempt: 2 }), '第 2 次执行')
  assert.equal(retrySummary({ status: 'SUCCEEDED', attempt: 1 }), '')
})

test('external wait uses UTC+8, does not infer a failure after the deadline', () => {
  const end = Date.parse('2026-12-31T16:00:00Z')
  assert.equal(waitUntil(end, end - 2500), '等待至 2027-01-01 00:00:00（北京时间） · 剩余 3 秒')
  assert.match(waitUntil(end, end + 1), /等待调度检查/)
})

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
