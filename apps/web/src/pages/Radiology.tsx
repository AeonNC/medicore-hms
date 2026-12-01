import { words } from '../words'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { dateTime, imagingStatus, imagingTone, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

/** Imaging worklist, critical findings and the procedure list. */
export default function Radiology() {
  const { can } = useAuth()
  const facilityId = useFacilityId()
  const orders = useQuery({
    queryKey: ['imaging-orders', facilityId],
    enabled: !!facilityId,
    refetchInterval: 15_000,
    queryFn: () => api<Schemas['ImagingOrderSummary'][]>(`/radiology/orders?facilityId=${facilityId}`),
  })

  return (
    <>
      <PageTitle>Radiology</PageTitle>
      <div className="space-y-6">
        <Alerts facilityId={facilityId} />
        <Card title="Orders">
          <ErrorNote error={orders.error} />
          {orders.isLoading ? <Skeleton /> : (
            <Table head={['Order', 'Patient', 'Procedure', 'Ordered', 'Booked for', 'Status']} empty={orders.data?.length === 0}>
              {orders.data?.map((o) => (
                <tr key={o.id}>
                  <td><Link className="font-medium text-brand-700 hover:underline" to={`/radiology/${o.id}`}>{o.orderNumber}</Link>
                    {o.priority === 'URGENT' && <> <Badge tone="red">urgent</Badge></>}</td>
                  <td>{o.patient?.name} <span className="font-mono text-sm text-slate-500">{o.patient?.mrn}</span></td>
                  <td>{o.procedureName}</td>
                  <td>{dateTime(o.orderedAt)}</td>
                  <td>{o.scheduledAt ? dateTime(o.scheduledAt) : '—'}</td>
                  <td><Badge tone={imagingTone(o.status)}>{imagingStatus[o.status!]}</Badge></td>
                </tr>
              ))}
            </Table>
          )}
        </Card>
        {can('rad.catalog') && <Procedures />}
      </div>
    </>
  )
}

function Alerts({ facilityId }: { facilityId?: string }) {
  const { can } = useAuth()
  const qc = useQueryClient()
  const alerts = useQuery({
    queryKey: ['imaging-alerts', facilityId],
    enabled: !!facilityId,
    refetchInterval: 15_000,
    queryFn: () => api<Schemas['ImagingAlertView'][]>(`/radiology/alerts?facilityId=${facilityId}`),
  })
  const ack = useMutation({
    mutationFn: ({ id, note }: { id: string; note: string }) => api(`/radiology/alerts/${id}/acknowledge`, { method: 'POST', body: { note } }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['imaging-alerts'] }),
  })
  const acknowledge = (id: string) => {
    const note = prompt('What was done?')?.trim()
    if (note) ack.mutate({ id, note })
  }

  if (!alerts.data?.length) return <ErrorNote error={alerts.error} />
  return (
    <section role="alert" className="rounded-xl bg-red-50 p-5 ring-1 ring-red-300">
      <h2 className="mb-3 text-xl font-semibold text-red-800">Critical findings ({alerts.data.length})</h2>
      <ErrorNote error={ack.error} />
      <ul className="space-y-3">
        {alerts.data.map((a) => (
          <li key={a.reportId} className="flex flex-wrap items-center justify-between gap-3">
            <span>
              <b>{a.patient?.name}</b> {a.patient?.mrn} · {a.procedureName} · <b>{a.impression ?? 'details restricted'}</b> · {dateTime(a.raisedAt)}{' '}
              <Link className="text-brand-700 underline" to={`/radiology/${a.orderId}`}>Open order</Link>
            </span>
            {can('rad.order') && <Button variant="danger" onClick={() => acknowledge(a.reportId!)}>Acknowledge</Button>}
          </li>
        ))}
      </ul>
    </section>
  )
}

const blank = { code: '', name: '', modality: 'XRAY', price: '', gstRate: '0' }

function Procedures() {
  const qc = useQueryClient()
  const procedures = useQuery({ queryKey: ['imaging-procedures'], queryFn: () => api<Schemas['ImagingProcedureView'][]>('/radiology/procedures') })
  const [form, setForm] = useState(blank)
  const create = useMutation({
    mutationFn: () => api('/radiology/procedures', { method: 'POST', body: { ...form, price: Number(form.price), gstRate: Number(form.gstRate) } }),
    onSuccess: () => { setForm(blank); qc.invalidateQueries({ queryKey: ['imaging-procedures'] }) },
  })
  const f = (k: keyof typeof blank) => ({ value: form[k], onChange: (e: { target: { value: string } }) => setForm({ ...form, [k]: e.target.value }) })

  return (
    <Card title="Procedures">
      <Table head={['Code', 'Procedure', 'Type', 'Price']} empty={procedures.data?.length === 0}>
        {procedures.data?.map((p) => (
          <tr key={p.id}><td className="font-mono">{p.code}</td><td>{p.name}</td><td>{p.modality?.toLowerCase()}</td><td>₹{p.price}</td></tr>
        ))}
      </Table>
      <form className="mt-4 grid gap-3 sm:grid-cols-5" onSubmit={(e) => { e.preventDefault(); create.mutate() }}>
        <Field label="Procedure code"><Input required {...f('code')} onChange={(e) => setForm({ ...form, code: e.target.value.toUpperCase() })} /></Field>
        <Field label="Procedure name"><Input required {...f('name')} /></Field>
        <Field label="Type"><Select {...f('modality')}>{['XRAY', 'ULTRASOUND', 'CT', 'MRI', 'OTHER'].map((m) => <option key={m} value={m}>{words(m)}</option>)}</Select></Field>
        <Field label="Price ₹"><Input required inputMode="decimal" {...f('price')} /></Field>
        <Field label="GST %"><Select {...f('gstRate')}>{['0', '5', '12', '18', '28'].map((x) => <option key={x} value={x}>{words(x)}</option>)}</Select></Field>
        <div className="sm:col-span-5"><ErrorNote error={create.error} /></div>
        <Button type="submit" variant="secondary" disabled={create.isPending}>Add procedure</Button>
      </form>
    </Card>
  )
}
