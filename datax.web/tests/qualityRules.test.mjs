import { test } from 'node:test'
import assert from 'node:assert/strict'
import { amountColumn, canRecheck, changeMetric, initialRule, rulePayload, thresholdError, windowTarget } from '../src/qualityRules.ts'

test('rechecks are restricted to successful individual runs with unresolved strong rules', () => {
  const run = { status: 'SUCCEEDED', triggerType: 'MANUAL', qualityStatus: 'BLOCKED' }
  for (const triggerType of ['MANUAL', 'CRON']) {
    for (const qualityStatus of ['BLOCKED', 'MISSING', 'RECHECK_FAILED']) {
      assert.equal(canRecheck({ ...run, triggerType, qualityStatus }), true)
    }
  }
  for (const qualityStatus of [null, 'PENDING', 'PASSED', 'RECHECKED', 'UNAVAILABLE']) {
    assert.equal(canRecheck({ ...run, qualityStatus }), false)
  }
  for (const change of [{ triggerType: 'WORKFLOW' }, { triggerType: 'BACKFILL' }, { backfillId: 1 }, { status: 'FAILED' }]) {
    assert.equal(canRecheck({ ...run, ...change }), false)
  }
})

test('counter rules default to one or more rows, zero nulls and zero duplicates', () => {
  assert.deepEqual(initialRule('ROW_COUNT'), {
    metric: 'ROW_COUNT', comparison: 'GE', threshold: '1', enabled: true, columnName: '', dateColumn: '', strongRule: false,
  })
  for (const metric of ['NULL_COUNT', 'DUPLICATE_COUNT']) {
    assert.equal(initialRule(metric).comparison, 'EQ')
    assert.equal(initialRule(metric).threshold, '0')
    for (const value of ['-1', '0.1', '2e2', '', '1'.repeat(39)]) assert.ok(thresholdError(metric, value))
    assert.equal(thresholdError(metric, '9007199254740993'), '')
  }
})

test('changing a metric preserves the scope, strength and disabled state', () => {
  const rule = { ...initialRule('SUM'), dateColumn: 'ordered_at', columnName: 'amount', enabled: false, strongRule: true }
  assert.deepEqual(changeMetric(rule, 'ROW_COUNT'), {
    ...initialRule('ROW_COUNT'), dateColumn: 'ordered_at', enabled: false, strongRule: true,
  })
})

test('toggling a daily rule sends its scope and strength without audit fields', () => {
  const rule = { ...initialRule('SUM'), dateColumn: 'created_at', columnName: 'value', strongRule: true }
  const saved = { ...rule, threshold: ' 90.01 ', id: 42, taskId: 2, addedBy: 0, valid: 1 }
  assert.deepEqual(rulePayload(saved, false), { ...rule, threshold: '90.01', enabled: false })
})

test('monetary thresholds stay exact and use decimals only', () => {
  for (const value of ['0', '-0.03', ' 9007199254740993.123456789012345678 ']) assert.equal(thresholdError('SUM', value), '')
  for (const value of ['', 'NaN', '1e-2', '3,000', '0.' + '2'.repeat(19)]) assert.ok(thresholdError('SUM', value))
})

test('amount fields match MySQL and PostgreSQL numeric metadata', () => {
  for (const type of ['bigint unsigned', 'decimal(18,2)', 'numeric(18, 2)', 'integer', 'double precision', 'int8']) {
    assert.equal(amountColumn(type), true)
  }
  for (const type of ['varchar(20)', 'json', 'interval', 'boolean', 'timestamp']) assert.equal(amountColumn(type), false)
})

test('reconciliation keeps independent source columns and daily scopes when toggled', () => {
  const rule = { ...initialRule('SUM'), dateColumn: 'dt', columnName: 'order_count', comparison: 'DA',
    sourceTable: 'shop_orders', sourceColumn: '', sourceDateColumn: 'ordered_at', strongRule: true }
  const saved = { ...rule, id: 13, taskId: 2, valid: 1 }
  assert.deepEqual(rulePayload(saved, false), { ...rule, enabled: false })
  assert.equal(rulePayload({ ...saved, dateColumn: '' }).sourceDateColumn, '')
  assert.equal(rulePayload({ ...saved, comparison: 'GE' }).sourceTable, undefined)
})

test('difference thresholds are nonnegative and only pure row differences require integers', () => {
  assert.equal(thresholdError('ROW_COUNT', '0.01', 'DP'), '')
  assert.ok(thresholdError('ROW_COUNT', '0.01', 'DA'))
  assert.equal(thresholdError('ROW_COUNT', '0.01', 'DA', 'amount'), '')
  assert.equal(thresholdError('SUM', '0.01', 'DA'), '')
  for (const comparison of ['DP', 'DA']) {
    for (const value of ['-0.01', '0.2%', '1e3', '', '3,000']) assert.ok(thresholdError('SUM', value, comparison))
  }
})

test('window reconciliation requires a single, unambiguous watermark mapping', () => {
  const mapping = { source: 'id', target: 'order_id' }
  const task = { mappingMode: 'FIELD', syncMode: 'INCREMENTAL', watermarkColumn: 'id', mappings: [mapping] }
  assert.equal(windowTarget(task), 'order_id')
  assert.equal(windowTarget({ ...task, syncMode: 'TIME' }), 'order_id')
  for (const change of [{ syncMode: 'FULL' }, { mappingMode: 'SQL' }, { watermarkColumn: 'ID' },
    { mappings: [mapping, { ...mapping, target: 'other' }] }, { mappings: [mapping, { ...mapping, source: 'other' }] }]) {
    assert.equal(windowTarget({ ...task, ...change }), '')
  }
})

test('window rules retain their scope when toggled and clear stale business day fields', () => {
  const rule = { ...initialRule('SUM'), comparison: 'DP', columnName: 'amount', sourceTable: 'orders',
    sourceColumn: 'paid', windowed: true, dateColumn: '', sourceDateColumn: '' }
  assert.deepEqual(rulePayload({ ...rule, dateColumn: 'day', sourceDateColumn: 'dt', id: 1 }, false),
    { ...rule, enabled: false })
  assert.equal(rulePayload({ ...rule, comparison: 'EQ' }).windowed, undefined)
  assert.equal(changeMetric(rule, 'ROW_COUNT').windowed, undefined)
})
