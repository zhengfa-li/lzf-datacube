import { test } from 'node:test'
import assert from 'node:assert/strict'
import { historyPath, pageCount } from '../src/historyModel.ts'
import {
  aggregate, alertTarget, duration, elapsed, handlingPath, kinds, rate, shanghaiToday, shiftMonth, weekdayOffset,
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
  const path = historyPath('/home/alerts', {
    projectId: 7, kind: 'QUALITY', handled: false, date: '2026-12-13', query: '  客户 & 50%_+  ', unused: undefined,
  }, 20)
  const params = Object.fromEntries(new URL(path, 'http://localhost').searchParams)
  assert.deepEqual(params, {
    projectId: '7', kind: 'QUALITY', handled: 'false', date: '2026-12-13', query: '客户 & 50%_+', size: '20',
  })
  assert.deepEqual(Object.keys(kinds).sort(), ['DEPENDENCY', 'EMPTY', 'FAILED', 'MISSED', 'QUALITY', 'SCHEMA', 'TIMEOUT', 'UNKNOWN'])
})

test('首页告警默认不限制项目，处理和查看时始终使用记录的项目与对象', () => {
  assert.equal(historyPath('/home/alerts', { projectId: undefined, handled: false }, 10),
    '/home/alerts?handled=false&size=10')
  const a = { id: 6, projectId: 72, runId: 7, objectId: 13, kind: 'FAILED', objectType: 'TASK' }
  assert.equal(handlingPath(a), '/alerts/6/handling?projectId=72')
  assert.deepEqual(alertTarget(a), { kind: 'log', id: 7 })
  assert.deepEqual(alertTarget({ ...a, objectType: 'WORKFLOW' }), { kind: 'workflow-run', id: 7 })
  const missed = { ...a, kind: 'MISSED', runId: 0 }
  assert.equal(alertTarget(missed), undefined)
  assert.deepEqual(alertTarget({ ...missed, missedFrom: '2026-01-01', missedTo: '2026-01-04' }),
    { kind: 'missed', objectType: 'TASK', objectId: 13, from: '2026-01-01', to: '2026-01-04' })
})

test('首页成功率剔除未完成与已取消实例，运行中耗时按服务端时区跨日计算', () => {
  assert.equal(rate(aggregate([{ ...day, cancelled: 2, running: 1 }]).successRate), '—')
  assert.equal(rate(aggregate([{ ...day, succeeded: 2, failed: 1, running: 3 }]).successRate), '66.7%')
  const startTime = '2026-03-08T23:59:59'
  assert.equal(elapsed({ startTime, endTime: '2026-03-09T00:00:01' }), '2 秒')
  assert.equal(elapsed({ startTime, status: 'RUNNING' }, Date.parse('2026-03-08T16:00:59Z')), '1 分 0 秒')
  assert.equal(elapsed({ startTime, status: 'UNKNOWN' }), '—')
  assert.equal(elapsed({ startTime, endTime: '2026-03-08T22:00:01' }), '—')
})

test('历史记录分页越过原上限并按后端总行数计算末页', () => {
  assert.equal(pageCount({ total: 0, size: 20 }), 1)
  assert.equal(pageCount({ total: 200, size: 20 }), 10)
  assert.equal(pageCount({ total: 201, size: 20 }), 11)
  assert.equal(historyPath('/runs/page', { projectId: 3, taskId: 10, query: '', trigger: 'BACKFILL' }, 20),
    '/runs/page?projectId=3&taskId=10&trigger=BACKFILL&size=20')
})
