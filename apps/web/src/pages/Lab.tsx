import { words } from '../words'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { dateTime, labStatus, labTone, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

/** Lab worklist, critical alerts and the test catalog. */
export default function Lab() {
  const { can } = useAuth()
  const facilityId = useFacilityId()
  const orders = useQuery({
    queryKey: ['lab-orders', facilityId],
    enabled: !!facilityId,
    refetchInterval: 15_000,
    queryFn: () => api<Schemas['LabOrderSummary'][]>(`/lab/orders?facilityId=${facilityId}`),
  })

  return (
    <>
      <PageTitle>Laboratory</PageTitle>
      <div className="space-y-6">
        <Alerts facilityId={facilityId} />
        <Card title="Orders">
          <ErrorNote error={orders.error} />
          {orders.isLoading ? <Skeleton /> : (
            <Table head={['Order', 'Patient', 'Tests', 'Sample', 'Ordered', 'Status']} empty={orders.data?.length === 0}>
              {orders.data?.map((o) => (
                <tr key={o.id}>
                  <td><Link className="font-medium text-brand-700 hover:underline" to={`/lab/${o.id}`}>{o.orderNumber}</Link>
                    {o.priority === 'URGENT' && <> <Badge tone="red">urgent</Badge></>}</td>
                  <td>{o.patient?.name} <span className="font-mono text-sm text-slate-500">{o.patient?.mrn}</span></td>
                  <td>{o.tests?.join(', ')}</td>
                  <td>{o.specimen?.toLowerCase()}<div className="font-mono text-sm text-slate-500">{o.sampleNumber}</div></td>
                  <td>{dateTime(o.orderedAt)}</td>
                  <td><Badge tone={labTone(o.status)}>{labStatus[o.status!]}</Badge></td>
                </tr>
              ))}
            </Table>
          )}
        </Card>
        {can('lab.catalog') && <Catalog />}
      </div>
    </>
  )
}

function Alerts({ facilityId }: { facilityId?: string }) {
  const { can } = useAuth()
  const qc = useQueryClient()
  const alerts = useQuery({
    queryKey: ['lab-alerts', facilityId],
    enabled: !!facilityId,
    refetchInterval: 15_000,
    queryFn: () => api<Schemas['LabAlertView'][]>(`/lab/alerts?facilityId=${facilityId}`),
  })
  const ack = useMutation({
    mutationFn: ({ id, note }: { id: string; note: string }) => api(`/lab/alerts/${id}/acknowledge`, { method: 'POST', body: { note } }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['lab-alerts'] }),
  })
  const acknowledge = (id: string) => {
    const note = prompt('What was done? (e.g. doctor informed, repeat sample)')?.trim()
    if (note) ack.mutate({ id, note })
  }

  if (!alerts.data?.length) return <ErrorNote error={alerts.error} />
  return (
    <section role="alert" className="rounded-xl bg-red-50 p-5 ring-1 ring-red-300">
      <h2 className="mb-3 text-xl font-semibold text-red-800">Critical results ({alerts.data.length})</h2>
      <ErrorNote error={ack.error} />
      <ul className="space-y-3">
        {alerts.data.map((a) => (
          <li key={a.id} className="flex flex-wrap items-center justify-between gap-3">
            <span>
              <b>{a.patient?.name}</b> {a.patient?.mrn} · {a.testName} <b>{a.value ? `${a.value} ${a.unit ?? ''}` : 'details restricted'}</b> · {dateTime(a.raisedAt)}{' '}
              <Link className="text-brand-700 underline" to={`/lab/${a.orderId}`}>Open order</Link>
            </span>
            {(can('lab.order') || can('lab.collect')) && <Button variant="danger" onClick={() => acknowledge(a.id!)}>Acknowledge</Button>}
          </li>
        ))}
      </ul>
    </section>
  )
}

const blank = { code: '', name: '', specimen: 'BLOOD', unit: '', refLow: '', refHigh: '', criticalLow: '', criticalHigh: '', price: '', gstRate: '0' }

function Catalog() {
  const qc = useQueryClient()
  const tests = useQuery({ queryKey: ['lab-tests'], queryFn: () => api<Schemas['LabTestView'][]>('/lab/tests') })
  const [form, setForm] = useState(blank)
  const optional = (v: string) => (v.trim() === '' ? null : Number(v))
  const create = useMutation({
    mutationFn: () => api('/lab/tests', { method: 'POST', body: {
      ...form, unit: form.unit || null, refLow: optional(form.refLow), refHigh: optional(form.refHigh),
      criticalLow: optional(form.criticalLow), criticalHigh: optional(form.criticalHigh), price: Number(form.price), gstRate: Number(form.gstRate) } }),
    onSuccess: () => { setForm(blank); qc.invalidateQueries({ queryKey: ['lab-tests'] }) },
  })
  const f = (k: keyof typeof blank) => ({ value: form[k], onChange: (e: { target: { value: string } }) => setForm({ ...form, [k]: e.target.value }) })

  return (
    <Card title="Test catalog">
      <Table head={['Code', 'Test', 'Sample', 'Normal range', 'Price']} empty={tests.data?.length === 0}>
        {tests.data?.map((t) => (
          <tr key={t.id}>
            <td className="font-mono">{t.code}</td><td>{t.name}</td><td>{t.specimen?.toLowerCase()}</td>
            <td>{t.refLow != null || t.refHigh != null ? `${t.refLow ?? ''} – ${t.refHigh ?? ''} ${t.unit ?? ''}` : 'text result'}</td>
            <td>₹{t.price}</td>
          </tr>
        ))}
      </Table>
      <form className="mt-4 grid gap-3 sm:grid-cols-4" onSubmit={(e) => { e.preventDefault(); create.mutate() }}>
        <Field label="Test code"><Input required {...f('code')} onChange={(e) => setForm({ ...form, code: e.target.value.toUpperCase() })} /></Field>
        <Field label="Test name"><Input required {...f('name')} /></Field>
        <Field label="Specimen"><Select {...f('specimen')}>{['BLOOD', 'URINE', 'STOOL', 'SWAB', 'SPUTUM', 'OTHER'].map((s) => <option key={s} value={s}>{words(s)}</option>)}</Select></Field>
        <Field label="Unit (numbers only)"><Input {...f('unit')} /></Field>
        <Field label="Normal from"><Input inputMode="decimal" {...f('refLow')} /></Field>
        <Field label="Normal to"><Input inputMode="decimal" {...f('refHigh')} /></Field>
        <Field label="Critical below"><Input inputMode="decimal" {...f('criticalLow')} /></Field>
        <Field label="Critical above"><Input inputMode="decimal" {...f('criticalHigh')} /></Field>
        <Field label="Price ₹"><Input required inputMode="decimal" {...f('price')} /></Field>
        <Field label="GST %"><Select {...f('gstRate')}>{['0', '5', '12', '18', '28'].map((x) => <option key={x} value={x}>{words(x)}</option>)}</Select></Field>
        <div className="sm:col-span-4"><ErrorNote error={create.error} /></div>
        <Button type="submit" variant="secondary" disabled={create.isPending}>Add test</Button>
      </form>
    </Card>
  )
}
