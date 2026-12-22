export type Filters = Record<string, string | number | boolean | undefined>

export interface HistoryPage<T> {
  total: number
  page: number
  size: number
  rows: T[]
}

export function historyPath(endpoint: string, filters: Filters, size: number) {
  const search = new URLSearchParams()
  for (const [name, value] of Object.entries(filters)) {
    if (value !== undefined && String(value).trim()) search.set(name, String(value).trim())
  }
  search.set('size', String(size))
  return endpoint + '?' + search.toString()
}

export function pageCount({ total, size }: Pick<HistoryPage<unknown>, 'total' | 'size'>) {
  return Math.max(1, Math.ceil(total / size))
}
