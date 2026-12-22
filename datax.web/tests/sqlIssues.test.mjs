import assert from 'node:assert/strict'
import test from 'node:test'
import { sqlIssueSummary } from '../src/sqlIssues.ts'

test('SQL 映射提示按严重程度计数，保留各级别', () => {
  const issues = ['INFO', 'BLOCKING', 'RISK', 'BLOCKING'].map(level => ({ level, message: 'check' }))
  assert.equal(sqlIssueSummary({ issues }), '2 项阻断 · 1 项风险 · 1 项提示')
  assert.equal(sqlIssueSummary({ issues: [issues[0]] }), '1 项提示')
})

test('SQL 映射兼容旧接口，空列表不显示提示', () => {
  assert.equal(sqlIssueSummary({ warnings: ['待确认'] }), '1 项待核对')
  assert.equal(sqlIssueSummary({ issues: [], warnings: [] }), '')
})
