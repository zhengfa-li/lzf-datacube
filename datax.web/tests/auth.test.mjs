import { test } from 'node:test'
import assert from 'node:assert/strict'
import { authEvents, clearSession, currentUser, login, logout, request } from '../src/api.ts'

function reply(data, status = 200, message = '') {
  return Response.json({ code: status === 200 ? 0 : status, message, data }, { status })
}

function mockApi(t, ...responses) {
  clearSession()
  const events = []
  const listener = event => events.push(event.type)
  for (const name of ['expired', 'logout']) {
    authEvents.addEventListener(name, listener)
    t.after(() => authEvents.removeEventListener(name, listener))
  }
  const requests = []
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    requests.push({ url, ...options })
    return responses.shift()
  })
  return { events, requests }
}

const anonymous = () => reply({ username: null, csrfToken: 'anonymous' })
const admin = () => reply({ username: 'admin', csrfToken: 'signed-in' })

test('登录使用表单并更新 CSRF，后续所有写请求及退出使用新令牌，退出后拒绝写入', async t => {
  const { events, requests } = mockApi(t, anonymous(), reply(null), admin(), reply([]),
    reply(null), reply(null), reply(null), reply(null))
  assert.equal(await currentUser(), null)
  assert.equal(await login('admin', 'a & +'), 'admin')
  assert.deepEqual(requests.map(r => [r.url, r.method]), [
    ['/api/auth/current', 'GET'], ['/api/auth/login', 'POST'], ['/api/auth/current', 'GET'],
  ])
  assert.equal(requests[1].headers.get('X-CSRF-TOKEN'), 'anonymous')
  assert.ok(requests[1].body instanceof URLSearchParams)
  assert.deepEqual(Object.fromEntries(requests[1].body), { username: 'admin', password: 'a & +' })
  assert.deepEqual(await request('/projects'), [])
  assert.equal(requests[3].headers.has('X-CSRF-TOKEN'), false)
  await request('/tasks', 'POST', { name: '测试' })
  await request('/tasks/1', 'PUT', { name: '已修改' })
  await request('/tasks/1', 'DELETE')
  await logout()
  assert.equal(requests[4].body, '{"name":"测试"}')
  assert.equal(requests[4].headers.get('Content-Type'), 'application/json')
  for (const r of requests.slice(4)) assert.equal(r.headers.get('X-CSRF-TOKEN'), 'signed-in')
  assert.equal(requests[7].url, '/api/auth/logout')
  assert.deepEqual(events, ['logout'])
  await assert.rejects(request('/tasks', 'POST'), /请先登录/)
  assert.equal(requests.length, 8)
})

test('账号或密码错误直接显示提示，可重新提交', async t => {
  const { events } = mockApi(t, anonymous(), reply(null, 401, '账号或密码错误'), reply(null), admin())
  await assert.rejects(login('admin', 'wrong'), /账号或密码错误/)
  assert.equal(await login('admin', 'correct'), 'admin')
  assert.deepEqual(events, [])
})

for (const status of [401, 403]) {
  test('写请求返回 ' + status + ' 后清理会话，不自动重试', async t => {
    const { events, requests } = mockApi(t, admin(), reply(null, status))
    assert.equal(await currentUser(), 'admin')
    await assert.rejects(request('/tasks/1/runs', 'POST'), /登录已失效/)
    assert.deepEqual(events, ['expired'])
    await assert.rejects(request('/tasks/1/runs', 'POST'), /请先登录/)
    assert.equal(requests.length, 2)
  })
}

test('旧轮询的迟到错误不清除新会话', async t => {
  const late = Promise.withResolvers()
  const { events } = mockApi(t, reply({ username: 'admin', csrfToken: 'old' }), late.promise, admin(), reply(null))
  await currentUser()
  const poll = request('/projects')
  await currentUser()
  late.resolve(reply(null, 401, '旧会话已失效'))
  await assert.rejects(poll, /旧会话已失效/)
  assert.deepEqual(events, [])
  await request('/tasks/1/runs', 'POST')
})

test('旧会话退出成功的迟到响应不清除重新登录后的令牌', async t => {
  const late = Promise.withResolvers()
  const { events, requests } = mockApi(t, reply({ username: 'admin', csrfToken: 'old' }), late.promise, admin(), reply(null))
  await currentUser()
  const signingOut = logout()
  await currentUser()
  late.resolve(reply(null))
  await signingOut
  await request('/tasks/1/runs', 'POST')
  assert.equal(requests.at(-1).headers.get('X-CSRF-TOKEN'), 'signed-in')
  assert.deepEqual(events, [])
})
