import { useState } from 'react'
import { request, type Task } from './api'
import { scheduleLimit, scheduleSelection } from './taskSchedule'
import { useWorkspace } from './workspace'

type Outcome = { id: number, success: boolean, message: string }

export function useTaskSchedules(rows: Task[]) {
  const { projectId, show, notify, refresh } = useWorkspace()
  const [selected, select] = useState<Task[]>([])
  const [errors, setErrors] = useState<string[]>([])
  const { targets, ids, first, all } = scheduleSelection(rows, selected, projectId)

  function change(enabled: boolean) {
    const label = enabled ? '启用调度' : '停用调度'
    show({
      kind: 'confirm', title: '批量' + label, label,
      message: '为选中的 ' + targets.length + ' 个任务' + label + '？' +
        (enabled ? '将逐个检查映射、强规则和调度计划，校验失败的任务保持原状。' : '保留 Cron 和增量位点，不影响工作流对这些任务的调用。'),
      action: async () => {
        const items = targets.map(({ id, configVersion }) => ({ id, configVersion }))
        const results = await request<Outcome[]>('/tasks/schedules', 'PUT', { projectId, enabled, items })
        const failures = results.filter(row => !row.success)
        setErrors(failures.map(row => (targets.find(task => task.id === row.id)?.name ?? '#' + row.id) + ' · ' + row.message))
        select([])
        show(null)
        refresh()
        notify(label + '成功 ' + (results.length - failures.length) + ' 个，失败 ' + failures.length + ' 个', !!failures.length)
      },
    })
  }

  const toolbar = (!!rows.length || !!errors.length) && <div className="task-bulk">
    {!!rows.length && <>
      <label className="check"><input type="checkbox" checked={all}
        onChange={e => select(e.target.checked ? first : [])} />{rows.length > scheduleLimit ? '选中前 ' + scheduleLimit + ' 个' : '全选当前结果'}</label>
      <small>已选 {targets.length} 个</small>
      <button className="link" disabled={!targets.length} onClick={() => change(true)}>批量启用调度</button>
      <button className="link" disabled={!targets.length} onClick={() => change(false)}>批量停用调度</button>
      {!!selected.length && <button className="link" onClick={() => select([])}>清空选择</button>}
    </>}
    {!!errors.length && <div className="alert" role="alert">
      <button className="link" onClick={() => setErrors([])}>关闭失败明细</button>
      {errors.map((message, index) => <div key={index}>{message}</div>)}
    </div>}
  </div>

  function checkbox(task: Task) {
    return <input type="checkbox" aria-label={'选择任务 ' + task.name} checked={ids.has(task.id)}
      disabled={targets.length >= scheduleLimit && !ids.has(task.id)}
      onChange={e => select(e.target.checked ? [...targets, task] : targets.filter(row => row.id !== task.id))} />
  }
  return { toolbar, checkbox }
}
