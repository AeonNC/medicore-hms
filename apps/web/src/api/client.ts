import type { components } from './schema'

/** Types generated from the API's OpenAPI spec: `npm run api:types` while the API is running. */
export type Schemas = components['schemas']

export class ApiError extends Error {
  status: number
  code: string
  fieldErrors: { field: string; message: string }[]
  details: Record<string, unknown>

  constructor(status: number, problem: Record<string, unknown>) {
    super((problem.detail as string) ?? 'Request failed')
    this.status = status
    this.code = (problem.code as string) ?? 'ERROR'
    this.fieldErrors = (problem.fieldErrors as ApiError['fieldErrors']) ?? []
    this.details = problem
  }
}

// The access token lives only in memory; the refresh token is an HttpOnly cookie the browser sends to /api/v1/auth.
let accessToken: string | null = null
let refreshing: Promise<boolean> | null = null
const NO_RETRY = ['/auth/login', '/auth/refresh', '/auth/logout']

/** One refresh at a time, however many requests hit 401 together. */
export function refreshSession(): Promise<boolean> {
  refreshing ??= fetch('/api/v1/auth/refresh', { method: 'POST' })
    .then(async (r) => {
      accessToken = r.ok ? ((await r.json()) as Schemas['TokenResponse']).accessToken ?? null : null
      return r.ok
    })
    .catch(() => false)
    .finally(() => (refreshing = null))
  return refreshing
}

/** Authenticated fetch with one silent refresh on 401; throws ApiError for any non-2xx response. */
export async function apiRaw(path: string, init: RequestInit = {}, retry = true): Promise<Response> {
  const res = await fetch('/api/v1' + path, {
    ...init,
    headers: { ...init.headers, ...(accessToken && { Authorization: `Bearer ${accessToken}` }) },
  })
  if (res.status === 401 && retry && !NO_RETRY.includes(path) && (await refreshSession())) return apiRaw(path, init, false)
  if (!res.ok) throw new ApiError(res.status, await res.json().catch(() => ({})))
  return res
}

export async function api<T = void>(path: string, init: { method?: string; body?: unknown } = {}): Promise<T> {
  const res = await apiRaw(path, {
    method: init.method ?? 'GET',
    headers: { 'Content-Type': 'application/json' },
    body: init.body === undefined ? undefined : JSON.stringify(init.body),
  })
  return (res.status === 204 ? undefined : await res.json()) as T
}

export async function login(username: string, password: string, code?: string) {
  accessToken = (await api<Schemas['TokenResponse']>('/auth/login', { method: 'POST', body: { username, password, code } })).accessToken ?? null
}

/** The server ends every session and answers with a new one. */
export async function changePassword(currentPassword: string, newPassword: string) {
  accessToken = (await api<Schemas['TokenResponse']>('/auth/password', { method: 'POST', body: { currentPassword, newPassword } })).accessToken ?? null
}

export async function logout() {
  await api('/auth/logout', { method: 'POST' }).catch(() => {})
  accessToken = null
}
