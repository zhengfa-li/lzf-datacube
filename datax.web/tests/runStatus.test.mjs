import { test } from 'node:test'
import assert from 'node:assert/strict'
import { checkingQuality, occupied, running } from '../src/api.ts'
import { canRecheck, qualityLabel } from '../src/qualityRules.ts'
import { estimatedWrites } from '../src/workspace.ts'
import { kinds } from '../src/operationsModel.ts'

test('待核对的任务仍占用目标表，写入量未知，不作为活动进程', () => {
  const run = { status: 'UNKNOWN', writeCount: 0 }
  assert.equal(kinds.UNKNOWN, '待核对')
  assert.equal(occupied(run), true)
  assert.equal(running(run), false)
  assert.equal(estimatedWrites(run), '未知')
  for (const status of ['RUNNING', 'QUEUED', 'RETRY_WAIT']) {
    assert.equal(occupied({ status }), true)
    assert.equal(running({ status }), true)
  }
  for (const status of ['SUCCEEDED', 'CANCELLED', 'FAILED']) {
    assert.equal(occupied({ status }), false)
    assert.equal(running({ status }), false)
  }
})

test('自动检测期间保留同表占用，弱规则检测中没有强规则状态也禁止重跑', () => {
  const run = { status: 'SUCCEEDED', triggerType: 'MANUAL', qualityPending: true }
  assert.equal(running(run), false)
  assert.equal(checkingQuality(run), true)
  assert.equal(occupied(run), true)
  assert.equal(qualityLabel(run), '质量检测中')
  assert.equal(canRecheck({ ...run, qualityStatus: 'MISSING' }), false)
  const released = { ...run, qualityPending: false }
  assert.equal(occupied(released), false)
  assert.equal(qualityLabel(released), '')
  assert.equal(canRecheck({ ...released, qualityStatus: 'MISSING' }), true)
})

test('旧实例仅有强规则待检测状态时仍需等待', () => {
  const run = { status: 'SUCCEEDED', qualityStatus: 'PENDING' }
  assert.equal(checkingQuality(run), true)
  assert.equal(qualityLabel(run), '强规则检测中')
  assert.equal(occupied({ ...run, qualityStatus: 'PASSED' }), false)
})
