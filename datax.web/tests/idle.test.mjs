import { test } from 'node:test'
import assert from 'node:assert/strict'
import { forgetActivity, rememberActivity, watchIdle } from '../src/idle.ts'

const minute = 60_000
function browser(t) {
  const storage = new Map()
  let now = Date.UTC(2026, 0, 1)
  t.mock.method(Date, 'now', () => now)
  const window = Object.assign(new EventTarget(), {
    setTimeout(callback, ms) { this.callback = callback; this.delay = ms },
    clearTimeout() { this.callback = undefined },
  })
  const localStorage = {
    setItem: (key, value) => storage.set(key, value),
    getItem: key => storage.get(key) ?? null,
    removeItem: key => storage.delete(key),
  }
  for (const [name, value] of Object.entries({ window, document: new EventTarget(), localStorage })) {
    const original = Object.getOwnPropertyDescriptor(globalThis, name)
    Object.defineProperty(globalThis, name, { configurable: true, value })
    t.after(() => {
      if (original) Object.defineProperty(globalThis, name, original)
      else delete globalThis[name]
    })
  }
  return { advance: minutes => { now += minutes * minute }, window }
}

test('刷新或重开页面沿用已有会话的剩余时间，后台轮询不延长闲置时间', t => {
  const { advance, window } = browser(t)
  const idle = t.mock.fn()
  const stop = watchIdle(idle, assert.fail)
  assert.equal(window.delay, 30 * minute)
  advance(16)
  stop()
  const close = watchIdle(idle, assert.fail)
  assert.equal(window.delay, 14 * minute)
  advance(14)
  window.callback()
  assert.equal(idle.mock.callCount(), 1)
  close()
})

test('主动操作及其他标签页活动会续期，跨标签退出后停止计时', t => {
  const { advance, window } = browser(t)
  const signedOut = t.mock.fn()
  const stop = watchIdle(assert.fail, signedOut)
  advance(20)
  window.dispatchEvent(new Event('keydown'))
  advance(10)
  window.callback()
  assert.equal(window.delay, 20 * minute)
  advance(10)
  rememberActivity()
  advance(10)
  window.callback()
  assert.equal(window.delay, 20 * minute)
  forgetActivity()
  window.dispatchEvent(Object.assign(new Event('storage'), { key: null }))
  assert.equal(signedOut.mock.callCount(), 1)
  assert.equal(window.callback, undefined)
  stop()
})

test('电脑休眠超过 30 分钟后首次交互不能重新激活会话', t => {
  const { advance, window } = browser(t)
  const idle = t.mock.fn()
  const stop = watchIdle(idle, assert.fail)
  advance(35)
  window.dispatchEvent(new Event('pointerdown'))
  assert.equal(idle.mock.callCount(), 1)
  stop()
})
