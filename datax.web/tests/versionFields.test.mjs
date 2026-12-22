import test from 'node:test'
import assert from 'node:assert/strict'
import { externalText, runWindow, versionLabel, versionText } from '../src/versionFields.ts'

test('运行详情保留大整数位点和时间窗口的开闭边界，不填补未知历史', () => {
  assert.equal(runWindow({ lowerBound: '0', upperBound: '9223372036854775807' }), '增量位点 (0, 9223372036854775807]')
  assert.equal(runWindow({ lowerBound: '2026-12-02 00:00:00', upperBound: '2026-12-03 00:00:00' }),
    '时间范围 [2026-12-02 00:00:00, 2026-12-03 00:00:00)')
  assert.equal(runWindow({ upperBound: '8' }), '增量上界 8（起点未记录）')
  assert.equal(runWindow({ upperBound: '' }), '')
})

test('配置版本按字段类型区分代码与实际表名', () => {
  assert.equal(versionLabel('watermarkColumn'), '增量字段')
  assert.equal(versionLabel('delayMinutes'), '延迟（分钟）')
  assert.equal(versionLabel('lookbackMinutes'), '回看（分钟）')
  assert.equal(versionText('syncMode', 'TIME', [], []), '时间增量')
  assert.equal(versionText('sourceTable', 'TIME', [], []), 'TIME')
  assert.equal(versionText('retryCount', 0, [], []), '0')
  assert.equal(versionText('enabled', false, [], []), '否')
  assert.equal(versionText('sourceId', 2, [{ id: 2, name: '销售' }], []), '销售 #2')
  assert.equal(versionText('targetId', 8, [], []), '#8')
})

test('版本差异保留未映射字段、连线方向和任务坐标', () => {
  assert.equal(versionText('mappings', [], [], []), '按同名字段匹配')
  assert.equal(versionText('mappings', [{ source: 'id', target: '' }], [], []), 'id → 未映射')
  assert.equal(versionText('edges', [{ source: 'a', target: 'b' }], [], []), 'a → b')
  assert.equal(versionText('nodes', [{ id: 'abc', taskId: 1, type: 'TASK', x: 3, y: 4 }], [],
    [{ id: 1, name: '每日汇总' }]), 'abc · 每日汇总 #1 (3, 4)')
})

test('工作流版本展示外部上游、检查范围与未就绪处理方式', () => {
  const node = { id: 'a', taskId: 1, type: 'TASK', x: 1, y: 2 }
  const format = external => versionText('nodes', [{ ...node, external }], [], [{ id: 2, name: '外部订单' }])
  assert.match(format({ taskId: 2, policy: 'SAME_DAY', block: true }), /外部订单 #2.*同业务日.*阻断/)
  assert.match(format({ taskId: 2, policy: 'RECENT', hours: 6, block: false }), /最近 6 小时.*告警并继续/)
  const rule = { taskId: 2, policy: 'SAME_DAY', block: true, waitMinutes: 5 }
  assert.match(format(rule), /最多等待 5 分钟.*阻断/)
  assert.match(externalText(rule, false), /本次不等待.*阻断/)
  assert.equal(externalText({ ...rule, waitMinutes: 0 }), externalText({ ...rule, waitMinutes: undefined }))
})
