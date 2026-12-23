import { useEffect, useState, type FormEvent, type ReactNode } from 'react'
import { Eye, EyeOff, LoaderCircle, LockKeyhole, UserRound } from 'lucide-react'
import { authEvents, clearSession, currentUser, login, logout, reason } from './api'
import { forgetActivity, rememberActivity, watchIdle } from './idle'
import { Illustration, Mark } from './Brand'
import { ErrorBox, Loading } from './ui'
import './login.css'

// 在完成会话校验之前不挂载工作台，匿名访问不会发起任何项目查询和轮询。
export function SessionGate({ children }: { children: (username: string) => ReactNode }) {
  const [username, setUsername] = useState<string | null>()
  const [notice, setNotice] = useState('')
  useEffect(() => {
    const controller = new AbortController()
    currentUser(controller.signal).then(user => {
      if (!controller.signal.aborted) setUsername(user)
    }).catch(err => {
      if (controller.signal.aborted) return
      setNotice(reason(err))
      setUsername(null)
    })
    function signedOut(event: Event) {
      setUsername(null)
      setNotice(event.type === 'expired' ? '登录已失效，请重新登录。' : '')
      if (event.type === 'logout') forgetActivity()
    }
    authEvents.addEventListener('logout', signedOut)
    authEvents.addEventListener('expired', signedOut)
    return () => {
      controller.abort()
      authEvents.removeEventListener('logout', signedOut)
      authEvents.removeEventListener('expired', signedOut)
    }
  }, [])
  useEffect(() => {
    if (!username) return
    return watchIdle(() => {
      setUsername(undefined)
      void logout().catch(() => clearSession())
    }, () => clearSession('logout'))
  }, [username])

  if (username === undefined) return <Loading />
  if (username) return children(username)
  return <Login notice={notice} onLogin={user => {
    rememberActivity()
    history.replaceState(history.state, '', '#home')
    setNotice('')
    setUsername(user)
  }} />
}

function Login({ notice, onLogin }: { notice: string, onLogin: (username: string) => void }) {
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [visible, setVisible] = useState(false)
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy) return
    const form = new FormData(event.currentTarget)
    setBusy(true)
    setError('')
    try {
      onLogin(await login(String(form.get('username')), String(form.get('password'))))
    } catch (err) {
      setError(reason(err))
    } finally {
      setBusy(false)
    }
  }
  return <main className="login">
    <div className="login-panel">
      <section className="login-brand">
        <div className="brand"><Mark />DataX</div>
        <h1>数据集成工作台</h1>
        <Illustration />
      </section>
      <form method="post" onSubmit={submit}>
        <h2>账号登录</h2>
        <ErrorBox message={error || notice} />
        <label className="field">用户名
          <span className="login-input"><UserRound size={17} />
            <input name="username" autoComplete="username" required placeholder="请输入用户名" /></span>
        </label>
        <div className="field">
          <label htmlFor="login-password">密码</label>
          <span className="login-input"><LockKeyhole size={17} />
            <input id="login-password" name="password" type={visible ? 'text' : 'password'}
              autoComplete="current-password" required placeholder="请输入密码" />
            <button type="button" className="icon" aria-label={visible ? '隐藏密码' : '显示密码'}
              onClick={() => setVisible(!visible)}>{visible ? <EyeOff size={17} /> : <Eye size={17} />}</button>
          </span>
        </div>
        <button type="submit" className="primary" disabled={busy}>
          {busy && <LoaderCircle className="spin" size={16} />}{busy ? '登录中…' : '登录'}
        </button>
      </form>
    </div>
  </main>
}
