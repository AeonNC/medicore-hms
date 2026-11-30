import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { labStatus, labTone } from '../shared'
import { Badge, Button, Card, ErrorNote, Select } from '../ui'

/** Laboratory tests on a visit or stay: what was ordered, and ordering more while it is open. */
export default function LabCard({ encounterId, canOrder }: { encounterId: string; canOrder: boolean }) {
  const qc = useQueryClient()
  const key = ['lab-encounter', encounterId]
  const orders = useQuery({ queryKey: key, queryFn: () => api<Schemas['LabOrderSummary'][]>(`/lab/orders?encounterId=${encounterId}`) })
  const tests = useQuery({ queryKey: ['lab-tests'], enabled: canOrder, queryFn: () => api<Schemas['LabTestView'][]>('/lab/tests') })
  const [chosen, setChosen] = useState<string[]>([])
  const [priority, setPriority] = useState('ROUTINE')
  const order = useMutation({
    mutationFn: () => api('/lab/orders', { method: 'POST', body: { encounterId, testIds: chosen, priority } }),
    onSuccess: () => { setChosen([]); qc.invalidateQueries({ queryKey: key }) },
  })

  return (
    <Card title="Lab tests">
      <ErrorNote error={orders.error ?? order.error} />
      {orders.data?.length === 0 && <p className="mb-3 text-slate-500">None ordered</p>}
      <ul className="mb-3 space-y-2">
        {orders.data?.map((o) => (
          <li key={o.id} className="flex flex-wrap items-center gap-2">
            <Link className="font-medium text-brand-700 underline" to={`/lab/${o.id}`}>{o.tests?.join(', ')}</Link>
            <Badge tone={labTone(o.status)}>{labStatus[o.status!]}</Badge>
          </li>
        ))}
      </ul>
      {canOrder && (
        <form onSubmit={(e) => { e.preventDefault(); order.mutate() }}>
          <fieldset className="mb-3 flex flex-wrap gap-2">
            <legend className="mb-2 text-sm font-medium text-slate-700">Order tests</legend>
            {tests.data?.map((t) => (
              <label key={t.id} className="flex min-h-11 items-center gap-2 rounded-lg px-3 ring-1 ring-slate-300 has-checked:bg-brand-50 has-checked:ring-brand-600">
                <input type="checkbox" checked={chosen.includes(t.id!)}
                       onChange={(e) => setChosen(e.target.checked ? [...chosen, t.id!] : chosen.filter((x) => x !== t.id))} />
                {t.name}
              </label>
            ))}
          </fieldset>
          <div className="flex flex-wrap gap-2">
            <Select className="max-w-40" value={priority} onChange={(e) => setPriority(e.target.value)} aria-label="Lab priority">
              <option value="ROUTINE">Routine</option>
              <option value="URGENT">Urgent</option>
            </Select>
            <Button type="submit" variant="secondary" disabled={chosen.length === 0 || order.isPending}>Send to lab</Button>
          </div>
        </form>
      )}
    </Card>
  )
}
