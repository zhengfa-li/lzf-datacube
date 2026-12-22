import assert from 'node:assert/strict'
import test from 'node:test'
import { mappingIssues, sameName, validWatermark } from '../src/taskMapping.ts'

const columns = (...names) => names.map(name => ({ name }))

function risks(from, to, nullable = false) {
  return mappingIssues([{ name: 'src', type: from, nullable }], [{ name: 'dst', type: to, nullable: false }],
    [{ source: 'src', target: 'dst' }])
}

test('字段兼容性按映射名检查，同一列的多项风险合并显示', () => {
  const result = risks('varchar(60)', 'character varying(30)', true)
  assert.equal(result.length, 1)
  assert.equal(result[0].level, 'RISK')
  assert.match(result[0].message, /src.*dst.*长度缩短.*来源可空/)
  assert.match(risks('decimal(12,3)', 'numeric(9,2)')[0].message, /整数位减少.*小数位减少/)
  assert.match(risks('numeric(12,2)', 'decimal(12,4)')[0].message, /整数位减少/)
  assert.match(risks('datetime(6)', 'date')[0].message, /时分秒/)
  assert.match(risks('timestamp without time zone', 'datetime(3)')[0].message, /时间小数秒精度降低/)
})

test('字段放宽、等价类型与未完成的映射不误报风险', () => {
  assert.deepEqual(risks('varchar(30)', 'character varying(60)'), [])
  assert.deepEqual(risks('decimal(12,3)', 'numeric(13, 4)'), [])
  assert.deepEqual(risks('datetime(6)', 'timestamp without time zone'), [])
  assert.deepEqual(mappingIssues([], [], [{ source: 'src', target: '' }]), [])
})

test('同名映射优先精确匹配，不受目标列顺序影响', () => {
  const source = columns('Name', 'ID', 'absent')
  const targets = columns('Name', 'name', 'id')
  const expected = [{ source: 'Name', target: 'Name' }, { source: 'ID', target: 'id' }]
  assert.deepEqual(sameName(source, targets), expected)
  assert.deepEqual(sameName(source, targets.toReversed()), expected)
})

test('大小写存在歧义时保留空目标供手选', () => {
  assert.deepEqual(sameName(columns('NAME'), columns('name', 'Name')), [{ source: 'NAME', target: '' }])
})

test('位点接受零、负数和超出 JS 安全整数范围的 20 位数字', () => {
  for (const value of ['0', ' -10 ', '18446744073709551615', '-12345678901234567890']) {
    assert.equal(validWatermark(value), true, value)
  }
})

test('拒绝空值、小数、指数和超过 20 位的位点', () => {
  for (const value of ['', ' ', '-', '1e5', '1.0', '1 2', '+1', '123456789012345678901']) {
    assert.equal(validWatermark(value), false, value)
  }
})
