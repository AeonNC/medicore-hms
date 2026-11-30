import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { useFacilityId } from '../shared'
import { Button, Card, ErrorNote, Input, PageTitle, Select, Skeleton } from '../ui'

const colours = {
  AVAILABLE: 'bg-green-50 ring-green-300', OCCUPIED: 'bg-red-50 ring-red-300', RESERVED: 'bg-amber-50 ring-amber-300',
  CLEANING: 'bg-white ring-slate-300', MAINTENANCE: 'bg-slate-100 ring-slate-300',
} as const
// Housekeeping moves a nurse may make; OCCUPIED is set only by admission/discharge.
const NEXT: Record<string, string[]> = {
  AVAILABLE: ['RESERVED', 'CLEANING', 'MAINTENANCE'], RESERVED: ['AVAILABLE'], CLEANING: ['AVAILABLE', 'MAINTENANCE'],
  MAINTENANCE: ['AVAILABLE', 'CLEANING'], OCCUPIED: [],
}

export default function Beds() {
  const { can } = useAuth()
  const facilityId = useFacilityId()
  const qc = useQueryClient()
  const key = ['wards', facilityId]
  const board = useQuery({
    queryKey: key,
    enabled: !!facilityId,
    refetchInterval: 30_000,
    queryFn: () => api<Schemas['WardView'][]>(`/org/facilities/${facilityId}/wards`),
  })
  const setStatus = useMutation({
    mutationFn: ({ bed, status }: { bed: Schemas['BedView']; status: string }) =>
      api(`/org/beds/${bed.id}/status`, { method: 'POST', body: { status, version: bed.version } }),
    onSettled: () => qc.invalidateQueries({ queryKey: key }),
  })
  const [ward, setWard] = useState({ code: '', name: '', type: 'GENERAL' })
  const addWard = useMutation({
    mutationFn: () => api(`/org/facilities/${facilityId}/wards`, { method: 'POST', body: ward }),
    onSuccess: () => { setWard({ code: '', name: '', type: 'GENERAL' }); qc.invalidateQueries({ queryKey: key }) },
  })
  const addBed = useMutation({
    mutationFn: ({ wardId, code }: { wardId: string; code: string }) => api(`/org/wards/${wardId}/beds`, { method: 'POST', body: { code } }),
    onSuccess: () => qc.invalidateQueries({ queryKey: key }),
  })
  const counts = (board.data ?? []).flatMap((w) => w.beds ?? []).reduce<Record<string, number>>((m, b) => ({ ...m, [b.status!]: (m[b.status!] ?? 0) + 1 }), {})

  return (
    <>
      <PageTitle>Bed board</PageTitle>
      <div className="space-y-6">
        <div className="flex flex-wrap gap-2">
          {Object.entries(colours).map(([s, c]) => <span key={s} className={`rounded-lg px-3 py-1 text-sm ring-1 ${c}`}>{s.toLowerCase()}: {counts[s] ?? 0}</span>)}
        </div>
        <ErrorNote error={board.error ?? setStatus.error ?? addBed.error} />
        {board.isLoading && <Skeleton />}
        {board.data?.map((w) => (
          <Card key={w.id} title={`${w.name} (${w.type})`}
                actions={can('bed.manage') && <Button variant="secondary" onClick={() => {
                  const code = prompt(`New bed code for ${w.name}, e.g. ${w.code}-${String((w.beds?.length ?? 0) + 1).padStart(2, '0')}`)
                  if (code?.trim()) addBed.mutate({ wardId: w.id!, code: code.trim().toUpperCase() })
                }}>Add bed</Button>}>
            <div className="grid grid-cols-[repeat(auto-fill,minmax(11rem,1fr))] gap-3">
              {w.beds?.map((b) => (
                <div key={b.id} className={`rounded-lg p-3 ring-1 ${colours[b.status!]}`}>
                  <div className="font-semibold">{b.code}</div>
                  <div className="text-sm text-slate-600">{b.room ?? ''}</div>
                  {can('bed.status') && NEXT[b.status!].length > 0 ? (
                    <Select aria-label={`Status of ${b.code}`} value={b.status} onChange={(e) => setStatus.mutate({ bed: b, status: e.target.value })}>
                      <option>{b.status}</option>
                      {NEXT[b.status!].map((s) => <option key={s}>{s}</option>)}
                    </Select>
                  ) : <div className="mt-2 text-sm">{b.status?.toLowerCase()}</div>}
                </div>
              ))}
            </div>
          </Card>
        ))}
        {can('bed.manage') && (
          <Card title="Add ward">
            <form className="grid gap-3 sm:grid-cols-[10rem_1fr_12rem_auto]" onSubmit={(e) => { e.preventDefault(); addWard.mutate() }}>
              <Input placeholder="Code" value={ward.code} onChange={(e) => setWard({ ...ward, code: e.target.value.toUpperCase() })} />
              <Input placeholder="Name" value={ward.name} onChange={(e) => setWard({ ...ward, name: e.target.value })} />
              <Select value={ward.type} onChange={(e) => setWard({ ...ward, type: e.target.value })}>
                {['GENERAL', 'PRIVATE', 'SEMI_PRIVATE', 'ICU', 'HDU', 'NICU', 'EMERGENCY', 'DAY_CARE'].map((t) => <option key={t}>{t}</option>)}
              </Select>
              <Button type="submit" disabled={!ward.code || !ward.name || addWard.isPending}>Add</Button>
            </form>
            <ErrorNote error={addWard.error} />
          </Card>
        )}
      </div>
    </>
  )
}
