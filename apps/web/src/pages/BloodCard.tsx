import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { bloodWords } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, Select } from '../ui'

/** Blood requested for a visit or stay. */
export default function BloodCard({ encounterId, canRequest }: { encounterId: string; canRequest: boolean }) {
  const qc = useQueryClient()
  const key = ['blood-encounter', encounterId]
  const requests = useQuery({ queryKey: key, queryFn: () => api<Schemas['BloodRequestView'][]>(`/blood-bank/requests?encounterId=${encounterId}`) })
  const [component, setComponent] = useState('PRBC')
  const [units, setUnits] = useState('1')
  const [urgency, setUrgency] = useState('ROUTINE')
  const [reason, setReason] = useState('')
  const send = useMutation({
    mutationFn: () => api('/blood-bank/requests', { method: 'POST', body: { encounterId, component, units: Number(units), urgency, reason } }),
    onSuccess: () => { setReason(''); qc.invalidateQueries({ queryKey: key }) },
  })

  return (
    <Card title="Blood">
      <ErrorNote error={requests.error ?? send.error} />
      {requests.data?.length === 0 && <p className="mb-3 text-slate-500">None requested</p>}
      <ul className="mb-3 space-y-2">
        {requests.data?.map((r) => (
          <li key={r.id} className="flex flex-wrap items-center gap-2">
            <Link className="font-medium text-brand-700 underline" to={`/blood-bank/${r.id}`}>{r.quantity} × {bloodWords[r.component!]}</Link>
            <Badge tone={r.status === 'FULFILLED' ? 'green' : r.status === 'CANCELLED' ? 'red' : 'amber'}>{r.status?.toLowerCase()}</Badge>
          </li>
        ))}
      </ul>
      {canRequest && (
        <details>
          <summary className="min-h-11 cursor-pointer font-medium text-brand-700">Request blood</summary>
          <form className="mt-2 grid gap-3 sm:grid-cols-2" onSubmit={(e) => { e.preventDefault(); send.mutate() }}>
            <Field label="Component"><Select value={component} onChange={(e) => setComponent(e.target.value)}>{Object.entries(bloodWords).map(([k, label]) => <option key={k} value={k}>{label}</option>)}</Select></Field>
            <Field label="Number of units"><Input inputMode="numeric" value={units} onChange={(e) => setUnits(e.target.value)} /></Field>
            <Field label="How soon"><Select value={urgency} onChange={(e) => setUrgency(e.target.value)}><option value="ROUTINE">Routine</option><option value="URGENT">Urgent</option></Select></Field>
            <Field label="Why blood is needed"><Input required pattern=".*\S.*" value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
            <Button type="submit" variant="secondary" disabled={!Number(units) || send.isPending}>Send request</Button>
          </form>
        </details>
      )}
    </Card>
  )
}
