import { test } from 'node:test'
import assert from 'node:assert/strict'
import { historyPath, pageCount } from '../src/historyModel.ts'
import {
  aggregate, duration, kinds, shanghaiToday, shiftMonth, weekdayOffset,
} from '../src/operationsModel.ts'

const day = { total: 0, succeeded: 0, failed: 0, running: 0, cancelled: 0, averageSeconds: 0 }

test('运维统计按东八区跨日，月切换处理闰年和跨年，周一为首列', () => {
  assert.equal(shanghaiToday(Date.parse('2026-12-31T15:59:59Z')), '2026-12-31')
  assert.equal(shanghaiToday(Date.parse('2026-12-31T16:00:00Z')), '2027-01-01')
  assert.equal(shiftMonth('2024-03', -1), '2024-02')
  assert.equal(shiftMonth('2026-12', 1), '2027-01')
  assert.equal(shiftMonth('2026-01', -1), '2025-12')
  assert.equal(weekdayOffset('2026-02'), 6)
  assert.equal(weekdayOffset('2026-06'), 0)
})

test('成功率只计成功和失败，平均耗时按各天实例数加权', () => {
  const actual = aggregate([
    { ...day, total: 5, succeeded: 2, failed: 1, cancelled: 1, running: 1, averageSeconds: 2 },
    { ...day, total: 1, failed: 1, averageSeconds: 30 },
    day,
  ])
  assert.deepEqual(actual, {
    total: 6, succeeded: 2, failed: 2, cancelled: 1, running: 1,
    successRate: 50, averageSeconds: 9,
  })
})

test('无完成实例时不显示虚假的成功率或耗时，零秒和零成功率仍可区分', () => {
  assert.equal(aggregate([]).successRate, null)
  assert.equal(aggregate([{ ...day, total: 2, running: 1, cancelled: 1 }]).averageSeconds, null)
  assert.equal(aggregate([{ ...day, total: 1, failed: 1 }]).successRate, 0)
  assert.equal(duration(null), '—')
  assert.equal(duration(0), '0 秒')
  assert.equal(duration(61), '1 分 1 秒')
  assert.equal(duration(3660), '1 小时 1 分')
})

test('告警筛选请求保留待处理条件、日期和特殊字符，空值不参与筛选', () => {
  const path = historyPath('/operations/alerts', {
    projectId: 7, kind: 'QUALITY', handled: false, date: '2026-12-13', query: '  客户 & 50%_+  ', unused: undefined,
  }, 20)
  const params = Object.fromEntries(new URL(path, 'http://localhost').searchParams)
  assert.deepEqual(params, {
    projectId: '7', kind: 'QUALITY', handled: 'false', date: '2026-12-13', query: '客户 & 50%_+', size: '20',
  })
  assert.deepEqual(Object.keys(kinds).sort(), ['DEPENDENCY', 'EMPTY', 'FAILED', 'MISSED', 'QUALITY', 'SCHEMA', 'TIMEOUT'])
})

test('历史记录分页越过原上限并按后端总行数计算末页', () => {
  assert.equal(pageCount({ total: 0, size: 20 }), 1)
  assert.equal(pageCount({ total: 200, size: 20 }), 10)
  assert.equal(pageCount({ total: 201, size: 20 }), 11)
  assert.equal(historyPath('/runs/page', { projectId: 3, taskId: 10, query: '', trigger: 'BACKFILL' }, 20),
    '/runs/page?projectId=3&taskId=10&trigger=BACKFILL&size=20')
})
