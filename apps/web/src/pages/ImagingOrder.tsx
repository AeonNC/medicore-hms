import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useParams } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { dateTime, imagingStatus, imagingTone, printSlip } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Skeleton } from '../ui'

type O = Schemas['ImagingOrderView']

function printReport(o: O) {
  const r = o.report!
  const bold = 'font-weight:700'
  printSlip([
    ['MediCore HMS · Radiology report', `${bold};font-size:18px`],
    [`${o.patient?.name} · ${o.patient?.mrn}`], [`${o.procedureName} · ${o.accessionNumber}`], [`Ordered by ${o.orderedBy}`, 'margin-bottom:12px'],
    ['Findings', bold], [r.findings ?? '', 'white-space:pre-wrap;margin-bottom:8px'],
    ['Impression', bold], [r.impression ?? '', 'white-space:pre-wrap;margin-bottom:8px'],
    ...(r.addendumReason ? [[`Addendum: ${r.addendumReason}. Earlier impression: ${r.previousImpression}`] as [string]] : []),
    [`Signed by ${r.signedBy}, ${dateTime(r.signedAt)}`],
  ])
}

/** One imaging order: booking, the study, the report and its signature. */
export default function ImagingOrder() {
  const { id } = useParams()
  const { can } = useAuth()
  const qc = useQueryClient()
  const order = useQuery({ queryKey: ['imaging-order', id], queryFn: () => api<O>(`/radiology/orders/${id}`) })
  const act = useMutation({
    mutationFn: ({ path, method = 'POST', body }: { path: string; method?: string; body?: unknown }) =>
      api<O>(`/radiology/orders/${id}/${path}`, { method, body }),
    onSuccess: (o) => {
      qc.setQueryData(['imaging-order', id], o)
      qc.invalidateQueries({ queryKey: ['imaging-alerts'] })
    },
  })
  const [when, setWhen] = useState('')

  if (order.isLoading) return <Skeleton />
  if (!order.data) return <ErrorNote error={order.error} />
  const o = order.data
  const booking = (o.status === 'ORDERED' || o.status === 'SCHEDULED') && can('rad.perform')
  const reporting = can('rad.report') && ['PERFORMED', 'REPORTED', 'SIGNED'].includes(o.status!)
  const cancel = () => {
    const reason = prompt('Why is this order cancelled?')?.trim()
    if (reason) act.mutate({ path: 'cancel', body: { reason } })
  }

  return (
    <>
      <PageTitle>{o.orderNumber} · {o.patient?.name}</PageTitle>
      <div className="mb-4 flex flex-wrap items-center gap-3">
        <Badge tone={imagingTone(o.status)}>{imagingStatus[o.status!]}</Badge>
        {o.priority === 'URGENT' && <Badge tone="red">urgent</Badge>}
        <span className="text-slate-600">{o.patient?.mrn} · {o.procedureName} · ordered by {o.orderedBy}, {dateTime(o.orderedAt)}</span>
        {o.clinicalNotes && <span className="text-slate-600">· {o.clinicalNotes}</span>}
        {o.cancelReason && <span className="text-slate-600">· {o.cancelReason}</span>}
      </div>
      <ErrorNote error={act.error} />
      <div className="space-y-6">
        {(o.accessionNumber || booking) && (
          <Card title="Study">
            {o.accessionNumber && (
              <p className="mb-3">
                <span className="font-mono">{o.accessionNumber}</span> · booked for {dateTime(o.scheduledAt)}
                {o.studyUid && <span className="block text-sm break-all text-slate-500">Study {o.studyUid} · test archive, no images stored</span>}
              </p>
            )}
            {booking && (
              <form className="flex flex-wrap items-end gap-2" onSubmit={(e) => { e.preventDefault(); act.mutate({ path: 'schedule', body: { scheduledAt: new Date(when).toISOString() } }) }}>
                <Field label="Date and time"><Input type="datetime-local" value={when} onChange={(e) => setWhen(e.target.value)} /></Field>
                <Button type="submit" variant="secondary" disabled={!when}>{o.status === 'SCHEDULED' ? 'Rebook' : 'Book'}</Button>
                {o.status === 'SCHEDULED' && <Button type="button" onClick={() => act.mutate({ path: 'perform' })}>Mark performed</Button>}
              </form>
            )}
          </Card>
        )}
        {(o.status === 'ORDERED' || o.status === 'SCHEDULED') && can('rad.order') && <Button variant="danger" onClick={cancel}>Cancel order</Button>}
        <Card title="Report">
          {o.report ? (
            <div className="space-y-2">
              {o.report.critical && <Badge tone="red">critical</Badge>}
              <p className="whitespace-pre-wrap"><b>Findings:</b> {o.report.findings}</p>
              <p className="whitespace-pre-wrap"><b>Impression:</b> {o.report.impression}</p>
              {o.report.addendumReason && <p className="text-sm text-slate-600">Addendum: {o.report.addendumReason}. Earlier impression: {o.report.previousImpression}</p>}
              <p className="text-sm text-slate-600">{o.report.signedBy ? `Signed by ${o.report.signedBy}, ${dateTime(o.report.signedAt)}` : `Draft by ${o.report.author}, not signed`}</p>
            </div>
          ) : <p className="text-slate-500">Not yet available</p>}
          <div className="mt-3 flex flex-wrap gap-2">
            {o.status === 'REPORTED' && can('rad.report') && <Button onClick={() => act.mutate({ path: 'sign' })}>Sign report</Button>}
            {o.report?.signedBy && <Button variant="secondary" onClick={() => printReport(o)}>Print report (or save as PDF)</Button>}
          </div>
        </Card>
        {reporting && <ReportForm key={o.status} order={o} save={(body) => act.mutateAsync({ path: 'report', method: 'PUT', body })} />}
      </div>
    </>
  )
}

function ReportForm({ order, save }: { order: O; save: (body: unknown) => Promise<unknown> }) {
  const draft = order.report && !order.report.signedBy ? order.report : undefined
  const signed = order.status === 'SIGNED'
  const [findings, setFindings] = useState(draft?.findings ?? '')
  const [impression, setImpression] = useState(draft?.impression ?? '')
  const [critical, setCritical] = useState(draft?.critical ?? false)
  const [reason, setReason] = useState(draft?.addendumReason ?? '')
  const area = (label: string, value: string, set: (v: string) => void) => (
    <label className="block space-y-1">
      <span className="text-sm font-medium text-slate-700">{label}</span>
      <textarea rows={3} className="w-full rounded-lg border border-slate-300 p-3" value={value} onChange={(e) => set(e.target.value)} />
    </label>
  )
  return (
    <Card title={signed ? 'Add an addendum' : 'Write the report'}>
      <form className="space-y-3" onSubmit={(e) => { e.preventDefault(); save({ findings, impression, critical, addendumReason: reason || null }).catch(() => undefined) }}>
        {area('Findings', findings, setFindings)}
        {area('Impression', impression, setImpression)}
        {(signed || draft?.addendumReason) && <Field label="Reason for the addendum"><Input value={reason} onChange={(e) => setReason(e.target.value)} /></Field>}
        <label className="flex min-h-11 items-center gap-2">
          <input type="checkbox" className="size-5" checked={critical} onChange={(e) => setCritical(e.target.checked)} /> Critical finding: alert the clinicians now
        </label>
        <Button type="submit" variant="secondary" disabled={!findings.trim() || !impression.trim()}>Save draft</Button>
      </form>
    </Card>
  )
}
