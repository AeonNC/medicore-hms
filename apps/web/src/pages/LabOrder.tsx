import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useParams } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { printSampleLabel } from '../barcode'
import { dateTime, labStatus, labTone, printSlip, type SlipLine } from '../shared'
import { Badge, Button, Card, ErrorNote, Input, PageTitle, Skeleton, Table } from '../ui'

type O = Schemas['LabOrderView']
type Item = Schemas['LabItemView']

const range = (i: Item) => (i.refLow != null || i.refHigh != null ? `${i.refLow ?? ''} – ${i.refHigh ?? ''}` : '—')

function printReport(o: O) {
  const bold = 'font-weight:700'
  const lines: SlipLine[] = [
    ['MediCore HMS · Laboratory report', `${bold};font-size:18px`],
    [`${o.patient?.name} · ${o.patient?.mrn}`], [`Order ${o.orderNumber} · Sample ${o.sampleNumber} (${o.specimen?.toLowerCase()})`],
    [`Ordered by ${o.orderedBy} · Collected ${dateTime(o.collectedAt)}`, 'margin-bottom:12px'],
  ]
  for (const i of o.items ?? []) {
    const r = i.result!
    const flag = r.flag && r.flag !== 'NORMAL' ? ` · ${r.flag}` : ''
    lines.push([`${i.name}: ${r.value} ${i.unit ?? ''}${flag}`, bold], [`Normal range: ${range(i)}`])
    if (r.correctionReason) lines.push([`Corrected from ${r.previousValue}: ${r.correctionReason}`])
    lines.push([`Validated by ${r.validatedBy}, ${dateTime(r.validatedAt)}`, 'margin-bottom:8px'])
  }
  printSlip(lines)
}

/** One specimen: each step of the bench workflow offers only what the status and the user's role allow. */
export default function LabOrder() {
  const { id } = useParams()
  const { can } = useAuth()
  const qc = useQueryClient()
  const order = useQuery({ queryKey: ['lab-order', id], queryFn: () => api<O>(`/lab/orders/${id}`) })
  const act = useMutation({
    mutationFn: ({ path, body }: { path: string; body?: unknown }) => api<O>(`/lab/orders/${id}/${path}`, { method: 'POST', body }),
    onSuccess: (o) => {
      qc.setQueryData(['lab-order', id], o)
      qc.invalidateQueries({ queryKey: ['lab-alerts'] })
    },
  })

  if (order.isLoading) return <Skeleton />
  if (!order.data) return <ErrorNote error={order.error} />
  const o = order.data
  const entering = can('lab.result') && ['RECEIVED', 'RESULTED', 'VALIDATED'].includes(o.status!)
  const label = () => printSampleLabel(o.sampleNumber!, [`${o.patient?.name} · ${o.patient?.mrn}`, `${o.specimen} · ${o.items?.map((i) => i.name).join(', ')}`])
  const cancel = () => {
    const reason = prompt('Why is this order cancelled?')?.trim()
    if (reason) act.mutate({ path: 'cancel', body: { reason } })
  }

  return (
    <>
      <PageTitle>{o.orderNumber} · {o.patient?.name}</PageTitle>
      <div className="mb-4 flex flex-wrap items-center gap-3">
        <Badge tone={labTone(o.status)}>{labStatus[o.status!]}</Badge>
        {o.priority === 'URGENT' && <Badge tone="red">urgent</Badge>}
        <span className="text-slate-600">{o.patient?.mrn} · {o.specimen?.toLowerCase()} · ordered by {o.orderedBy}, {dateTime(o.orderedAt)}</span>
        {o.sampleNumber && <span className="font-mono">{o.sampleNumber}</span>}
        {o.cancelReason && <span className="text-slate-600">· {o.cancelReason}</span>}
      </div>
      <ErrorNote error={act.error} />
      <div className="mb-4 flex flex-wrap gap-2">
        {o.status === 'ORDERED' && can('lab.collect') && <Button onClick={() => act.mutate({ path: 'collect' })}>Collect sample</Button>}
        {o.status === 'ORDERED' && can('lab.order') && <Button variant="danger" onClick={cancel}>Cancel order</Button>}
        {o.sampleNumber && can('lab.collect') && <Button variant="secondary" onClick={label}>Print label</Button>}
        {o.status === 'COLLECTED' && can('lab.result') && <Button onClick={() => act.mutate({ path: 'receive' })}>Receive in lab</Button>}
        {o.status === 'RESULTED' && can('lab.validate') && <Button onClick={() => act.mutate({ path: 'validate' })}>Validate results</Button>}
        {o.status === 'VALIDATED' && <Button variant="secondary" onClick={() => printReport(o)}>Print report (or save as PDF)</Button>}
      </div>
      <Card title="Results">
        <Table head={['Test', 'Result', 'Normal range', 'Status', '']}>
          {o.items?.map((i) => (
            <ResultRow key={i.id} item={i} entering={entering} save={(body) => act.mutateAsync({ path: 'results', body })} />
          ))}
        </Table>
      </Card>
    </>
  )
}

function ResultRow({ item, entering, save }: { item: Item; entering: boolean; save: (body: unknown) => Promise<unknown> }) {
  const [value, setValue] = useState('')
  const r = item.result
  const submit = async () => {
    const correctionReason = r ? prompt(`Why is ${r.value} being corrected?`)?.trim() : undefined
    if (r && !correctionReason) return
    await save({ itemId: item.id, value, correctionReason }).then(() => setValue('')).catch(() => undefined)
  }
  return (
    <tr>
      <td className="font-medium">{item.name}</td>
      <td>
        {r ? (
          <>
            <b>{r.value}</b> {item.unit}{' '}
            {r.flag && r.flag !== 'NORMAL' && <Badge tone={r.flag === 'CRITICAL' ? 'red' : 'amber'}>{r.flag.toLowerCase()}</Badge>}
            {r.correctionReason && <div className="text-sm text-slate-500">Corrected from {r.previousValue}: {r.correctionReason}</div>}
          </>
        ) : <span className="text-slate-500">Not yet available</span>}
      </td>
      <td>{range(item)} {item.refLow != null || item.refHigh != null ? item.unit : ''}</td>
      <td>{r ? (r.validatedAt ? `Validated by ${r.validatedBy}` : 'Not validated') : '—'}</td>
      <td>
        {entering && (
          <form className="flex gap-2" onSubmit={(e) => { e.preventDefault(); submit() }}>
            <Input required pattern=".*\S.*" aria-label={`Result for ${item.name}`} value={value} onChange={(e) => setValue(e.target.value)} />
            <Button type="submit" variant="secondary" className="shrink-0">{r ? 'Correct' : 'Save'}</Button>
          </form>
        )}
      </td>
    </tr>
  )
}
