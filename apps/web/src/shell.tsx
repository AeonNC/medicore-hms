import { useIsFetching, useQueryClient, type Query } from '@tanstack/react-query'
import { useCallback, useEffect, useSyncExternalStore } from 'react'
import { useLocation } from 'react-router'
import { ApiError } from './api/client'
import { NAV } from './nav'
import { Button, PageTitle } from './ui'

const APP = 'MediCore HMS'

/** Detail screens by their first path segment. */
const DETAIL: Record<string, string> = {
  patients: 'Patient', encounters: 'Visit', inpatient: 'Inpatient stay', lab: 'Lab order', radiology: 'Imaging order',
  theatre: 'Surgery', 'blood-bank': 'Blood request', bills: 'Bill', pharmacy: 'Dispense', payroll: 'Pay run',
}

function nameOf(path: string) {
  if (path === '/') return 'Home'
  if (path === '/account') return 'My account'
  if (path === '/my-work') return 'My work'
  const [, first, second] = path.split('/')
  return NAV.find((n) => n.to === path)?.label ?? (second && DETAIL[first]) ?? 'Page not found'
}

/** Names the browser tab from the address, never from page content: titles stay in browser history, patient names must not. */
export function useTitle() {
  const { pathname } = useLocation()
  useEffect(() => { document.title = `${nameOf(pathname)} · ${APP}` }, [pathname])
}

export function NotFound() {
  return (
    <>
      <PageTitle>Page not found</PageTitle>
      <p>There is no screen at this address. Choose one from the menu.</p>
    </>
  )
}

/** A refusal (4xx) is explained by the screen itself; this is for loads that simply did not work. */
const failed = (q: Query) => q.state.status === 'error' && !(q.state.error instanceof ApiError && q.state.error.status < 500)

/** Loading and failure for every screen, whatever it fetches. */
export function LoadState() {
  const client = useQueryClient()
  const loading = useIsFetching({ predicate: (q) => q.state.data === undefined }) > 0
  const broken = useSyncExternalStore(
    useCallback((changed: () => void) => client.getQueryCache().subscribe(changed), [client]),
    () => client.getQueryCache().findAll({ type: 'active' }).some(failed),
  )
  return (
    <>
      {loading && <p role="status" className="mb-4 text-slate-500">Loading…</p>}
      {broken && (
        <div role="alert" className="mb-4 flex flex-wrap items-center justify-between gap-3 rounded-lg bg-red-50 p-3 text-red-800 ring-1 ring-red-200">
          <span>Some information could not be loaded. Check your connection.</span>
          <Button variant="secondary" onClick={() => client.refetchQueries({ type: 'active', predicate: failed })}>Try again</Button>
        </div>
      )}
    </>
  )
}
