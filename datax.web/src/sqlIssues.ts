import type { SqlIssue } from './api'

export const issueLabels = { BLOCKING: '阻断', RISK: '风险', INFO: '提示' }

export function sqlIssueSummary({ issues, warnings }: { issues?: SqlIssue[], warnings?: string[] }): string {
  if (!issues?.length) return warnings?.length ? warnings.length + ' 项待核对' : ''
  const counts = { BLOCKING: 0, RISK: 0, INFO: 0 }
  for (const { level } of issues) counts[level]++
  return (Object.keys(counts) as SqlIssue['level'][]).filter(level => counts[level])
    .map(level => counts[level] + ' 项' + issueLabels[level]).join(' · ')
}
