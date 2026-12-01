import { words } from '../words'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { daysUntil, inr, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

type A = Schemas['AssetView']

const blank = { name: '', category: 'EQUIPMENT', location: '', serialNumber: '', purchasedOn: '', cost: '', warrantyUntil: '', nextServiceDue: '' }
const statusWords: Record<string, string> = { IN_USE: 'In use', UNDER_REPAIR: 'Under repair', RETIRED: 'Retired' }
const events: Record<string, string> = { SERVICE: 'Serviced', REPAIR: 'Sent for repair', MOVE: 'Moved', RETIRE: 'Retired' }

export default function AssetRegister() {
  const { can } = useAuth()
  const qc = useQueryClient()
  const facilityId = useFacilityId()
  const assets = useQuery({ queryKey: ['assets', facilityId], enabled: !!facilityId, queryFn: () => api<A[]>(`/assets?facilityId=${facilityId}`) })
  const [form, setForm] = useState(blank)
  const refresh = () => qc.invalidateQueries({ queryKey: ['assets'] })
  const create = useMutation({
    mutationFn: () => api('/assets', { method: 'POST', body: {
      ...Object.fromEntries(Object.entries(form).map(([k, v]) => [k, v === '' ? null : v])), cost: form.cost === '' ? null : Number(form.cost), facilityId } }),
    onSuccess: () => { setForm(blank); refresh() },
  })
  const record = useMutation({
    mutationFn: ({ id, body }: { id: string; body: unknown }) => api(`/assets/${id}/events`, { method: 'POST', body }),
    onSuccess: refresh,
  })
  const add = (a: A, type: 'SERVICE' | 'REPAIR' | 'MOVE' | 'RETIRE') => {
    const location = type === 'MOVE' ? prompt(`Where is "${a.name}" now?`)?.trim() : null
    if (type === 'MOVE' && !location) return
    const note = prompt(`Note: ${events[type].toLowerCase()}`)?.trim()
    if (!note) return
    const nextServiceDue = type === 'SERVICE' ? prompt('Next service due (YYYY-MM-DD, optional)')?.trim() || null : null
    record.mutate({ id: a.id!, body: { type, note, location, nextServiceDue } })
  }
  const f = (k: keyof typeof blank) => ({ value: form[k], onChange: (e: { target: { value: string } }) => setForm({ ...form, [k]: e.target.value }) })

  return (
    <>
      <PageTitle>Asset register</PageTitle>
      <div className="space-y-6">
        {can('asset.manage') && (
          <Card title="Add asset">
            <form className="grid gap-3 sm:grid-cols-4" onSubmit={(e) => { e.preventDefault(); create.mutate() }}>
              <Field label="Asset name"><Input required pattern=".*\S.*" {...f('name')} /></Field>
              <Field label="Category"><Select {...f('category')}>{['EQUIPMENT', 'FURNITURE', 'IT', 'VEHICLE', 'OTHER'].map((c) => <option key={c} value={c}>{words(c)}</option>)}</Select></Field>
              <Field label="Location"><Input {...f('location')} /></Field>
              <Field label="Serial number"><Input {...f('serialNumber')} /></Field>
              <Field label="Bought on"><Input type="date" {...f('purchasedOn')} /></Field>
              <Field label="Cost ₹"><Input inputMode="decimal" {...f('cost')} /></Field>
              <Field label="Warranty until"><Input type="date" {...f('warrantyUntil')} /></Field>
              <Field label="Next service due"><Input type="date" {...f('nextServiceDue')} /></Field>
              <div className="sm:col-span-4"><ErrorNote error={create.error} /></div>
              <Button type="submit" disabled={create.isPending}>Add asset</Button>
            </form>
          </Card>
        )}
        <Card>
          <ErrorNote error={assets.error ?? record.error} />
          {assets.isLoading ? <Skeleton /> : (
            <Table head={['Tag', 'Asset', 'Location', 'Service due', 'Status', 'History', '']} empty={assets.data?.length === 0}>
              {assets.data?.map((a) => (
                <tr key={a.id}>
                  <td className="font-mono">{a.tag}</td>
                  <td>{a.name}<div className="text-sm text-slate-500">{a.serialNumber}{a.cost != null && ` · ${inr(a.cost)}`}{a.warrantyUntil && ` · warranty to ${a.warrantyUntil}`}</div></td>
                  <td>{a.location ?? '—'}</td>
                  <td>{a.nextServiceDue ?? '—'}{a.status !== 'RETIRED' && a.nextServiceDue && daysUntil(a.nextServiceDue) < 0 && <> <Badge tone="red">overdue</Badge></>}</td>
                  <td><Badge tone={a.status === 'IN_USE' ? 'green' : a.status === 'RETIRED' ? 'slate' : 'amber'}>{statusWords[a.status!]}</Badge></td>
                  <td className="text-sm">{a.history?.map((h, n) => <div key={n}>{events[h.type!]}: {h.note}</div>)}</td>
                  <td className="space-x-2 space-y-2 text-right">
                    {can('asset.manage') && a.status !== 'RETIRED' && (
                      <>
                        <Button variant="secondary" onClick={() => add(a, 'SERVICE')}>Service</Button>
                        <Button variant="secondary" onClick={() => add(a, 'REPAIR')}>Repair</Button>
                        <Button variant="secondary" onClick={() => add(a, 'MOVE')}>Move</Button>
                        <Button variant="danger" onClick={() => add(a, 'RETIRE')}>Retire</Button>
                      </>
                    )}
                  </td>
                </tr>
              ))}
            </Table>
          )}
        </Card>
      </div>
    </>
  )
}
