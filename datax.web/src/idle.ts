// 后台轮询也会续期服务端 Session。只在用户主动操作时更新活动时间，所有标签页共享。
const key = 'datax.web.lastActivity'
const timeout = 30 * 60_000

export function rememberActivity() {
  localStorage.setItem(key, String(Date.now()))
}

export function forgetActivity() {
  localStorage.removeItem(key)
}

export function watchIdle(onIdle: () => void, onSignedOut: () => void) {
  if (!localStorage.getItem(key)) rememberActivity()
  let timer: number
  let stopped = false
  function check() {
    if (stopped) return
    window.clearTimeout(timer)
    const last = Number(localStorage.getItem(key))
    const left = timeout - (Date.now() - last)
    if (last > 0 && left > 0) {
      timer = window.setTimeout(check, left)
      return
    }
    stopped = true
    if (!last) onSignedOut()
    else onIdle()
  }
  function activity() {
    const elapsed = Date.now() - Number(localStorage.getItem(key))
    if (elapsed >= timeout) check()
    else if (!stopped && elapsed >= 1000) rememberActivity()
  }
  function sync(event: StorageEvent) {
    if (event.key === key || event.key === null) check()
  }
  const events = ['pointerdown', 'keydown', 'wheel', 'touchstart']
  events.forEach(name => window.addEventListener(name, activity, { capture: true, passive: true }))
  window.addEventListener('storage', sync)
  document.addEventListener('visibilitychange', check)
  check()
  return () => {
    window.clearTimeout(timer)
    events.forEach(name => window.removeEventListener(name, activity, true))
    window.removeEventListener('storage', sync)
    document.removeEventListener('visibilitychange', check)
  }
}
