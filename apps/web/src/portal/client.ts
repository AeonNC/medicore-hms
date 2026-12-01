import { ApiError } from '../api/client'

/**
 * The portal's own small client. The patient's token lives only in memory: closing or reloading the page signs out.
 * It never touches the staff client, whose tokens do not work here.
 */
let token: string | null = null
let onEnded: () => void = () => {}

export const setToken = (value: string | null) => { token = value }
export const whenEnded = (handler: () => void) => { onEnded = handler }

export async function portal<T = void>(path: string, init: { method?: string; body?: unknown } = {}): Promise<T> {
  const res = await fetch(`/api/v1/portal${path}`, {
    method: init.method ?? 'GET',
    headers: { 'Content-Type': 'application/json', ...(token && { Authorization: `Bearer ${token}` }) },
    body: init.body === undefined ? undefined : JSON.stringify(init.body),
  })
  if (!res.ok) {
    const problem = await res.json().catch(() => ({}))
    // A token that stopped working (expired, or access ended) sends the patient back to sign in.
    if (token && (res.status === 401 || problem.code === 'PORTAL_ACCESS_ENDED')) onEnded()
    throw new ApiError(res.status, problem)
  }
  return (res.status === 204 || res.headers.get('content-length') === '0' ? undefined : await res.json().catch(() => undefined)) as T
}
