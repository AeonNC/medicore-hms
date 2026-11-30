import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { imagingStatus, imagingTone } from '../shared'
import { Badge, Button, Card, ErrorNote, Input, Select } from '../ui'

/** Imaging on a visit or stay: what was ordered, and ordering more while it is open. */
export default function ImagingCard({ encounterId, canOrder }: { encounterId: string; canOrder: boolean }) {
  const qc = useQueryClient()
  const key = ['imaging-encounter', encounterId]
  const orders = useQuery({ queryKey: key, queryFn: () => api<Schemas['ImagingOrderSummary'][]>(`/radiology/orders?encounterId=${encounterId}`) })
  const procedures = useQuery({ queryKey: ['imaging-procedures'], enabled: canOrder, queryFn: () => api<Schemas['ImagingProcedureView'][]>('/radiology/procedures') })
  const [procedureId, setProcedureId] = useState('')
  const [priority, setPriority] = useState('ROUTINE')
  const [notes, setNotes] = useState('')
  const order = useMutation({
    mutationFn: () => api('/radiology/orders', { method: 'POST', body: { encounterId, procedureId, priority, clinicalNotes: notes || null } }),
    onSuccess: () => { setProcedureId(''); setNotes(''); qc.invalidateQueries({ queryKey: key }) },
  })

  return (
    <Card title="Imaging">
      <ErrorNote error={orders.error ?? order.error} />
      {orders.data?.length === 0 && <p className="mb-3 text-slate-500">None ordered</p>}
      <ul className="mb-3 space-y-2">
        {orders.data?.map((o) => (
          <li key={o.id} className="flex flex-wrap items-center gap-2">
            <Link className="font-medium text-brand-700 underline" to={`/radiology/${o.id}`}>{o.procedureName}</Link>
            <Badge tone={imagingTone(o.status)}>{imagingStatus[o.status!]}</Badge>
          </li>
        ))}
      </ul>
      {canOrder && (
        <form className="grid gap-2" onSubmit={(e) => { e.preventDefault(); order.mutate() }}>
          <Select value={procedureId} onChange={(e) => setProcedureId(e.target.value)} aria-label="Imaging procedure">
            <option value="">Choose a procedure…</option>
            {procedures.data?.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
          </Select>
          <Input placeholder="Why it is needed" value={notes} onChange={(e) => setNotes(e.target.value)} />
          <div className="flex flex-wrap gap-2">
            <Select className="max-w-40" value={priority} onChange={(e) => setPriority(e.target.value)} aria-label="Imaging priority">
              <option value="ROUTINE">Routine</option>
              <option value="URGENT">Urgent</option>
            </Select>
            <Button type="submit" variant="secondary" disabled={!procedureId || order.isPending}>Send to radiology</Button>
          </div>
        </form>
      )}
    </Card>
  )
}
