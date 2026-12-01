import { words } from '../words'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useParams } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { bloodWords, dateTime } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, PageTitle, Select, Skeleton, Table } from '../ui'

type R = Schemas['BloodRequestView']

/** One request: cross-match, issue, take back, record the transfusion. The server re-checks every safety rule. */
export default function BloodRequest() {
  const { id } = useParams()
  const { can } = useAuth()
  const qc = useQueryClient()
  const request = useQuery({ queryKey: ['blood-request', id], queryFn: () => api<R>(`/blood-bank/requests/${id}`) })
  const act = useMutation({
    mutationFn: ({ path, body }: { path: string; body: unknown }) => api(path, { method: 'POST', body }),
    onSettled: () => ['blood-request', 'blood-units'].forEach((k) => qc.invalidateQueries({ queryKey: [k] })),
  })

  if (request.isLoading) return <Skeleton />
  if (!request.data) return <ErrorNote error={request.error} />
  const r = request.data
  const base = `/blood-bank/requests/${id}`
  const ask = (message: string) => prompt(message)?.trim()

  const issue = (unitId: string) => {
    const collectedBy = ask('Who is collecting the unit?')
    if (collectedBy) act.mutate({ path: `${base}/issue`, body: { unitId, collectedBy } })
  }
  const takeBack = (unitId: string) => {
    const reason = ask('Why is the unit coming back?')
    if (reason) act.mutate({ path: `/blood-bank/units/${unitId}/return`, body: { reason, sealIntact: confirm('Is the seal intact? OK for yes, Cancel for no.') } })
  }
  const transfused = (unitId: string) => {
    const note = ask('Transfusion note (any reaction?)')
    if (note) act.mutate({ path: `/blood-bank/units/${unitId}/transfused`, body: { note } })
  }
  const cancel = () => {
    const reason = ask('Why is this request cancelled?')
    if (reason) act.mutate({ path: `${base}/cancel`, body: { reason } })
  }

  return (
    <>
      <PageTitle>{r.requestNumber} · {r.patient?.name}</PageTitle>
      <div className="mb-4 flex flex-wrap items-center gap-3">
        <Badge tone={r.status === 'FULFILLED' ? 'green' : r.status === 'CANCELLED' ? 'red' : 'amber'}>{r.status?.toLowerCase()}</Badge>
        {r.urgency === 'URGENT' && <Badge tone="red">urgent</Badge>}
        <span>{r.quantity} × {bloodWords[r.component!]}</span>
        <span>Patient group: <b>{r.patientGroup ?? 'not yet tested'}</b></span>
        <span className="text-slate-600">{r.patient?.mrn} · {r.reason} · {r.requestedBy}, {dateTime(r.requestedAt)}</span>
      </div>
      <ErrorNote error={act.error} />
      <div className="space-y-6">
        <Card title="Units for this patient">
          <Table head={['Unit', 'Group', 'Expires', 'Status', '']} empty={r.units?.length === 0}>
            {r.units?.map((u) => (
              <tr key={u.id}>
                <td className="font-mono">{u.unitNumber}</td><td className="font-semibold">{u.group}</td><td>{dateTime(u.expiresAt)}</td>
                <td><Badge tone={u.status === 'TRANSFUSED' ? 'green' : 'amber'}>{u.status === 'RESERVED' ? 'matched, held' : u.status?.toLowerCase()}</Badge></td>
                <td className="space-x-2 text-right">
                  {u.status === 'RESERVED' && can('bb.issue') && <Button onClick={() => issue(u.id!)}>Issue</Button>}
                  {u.status === 'ISSUED' && can('bb.transfuse') && <Button onClick={() => transfused(u.id!)}>Transfused</Button>}
                  {u.status === 'ISSUED' && can('bb.issue') && <Button variant="secondary" onClick={() => takeBack(u.id!)}>Take back</Button>}
                </td>
              </tr>
            ))}
          </Table>
        </Card>
        {r.status === 'OPEN' && can('bb.issue') && <Crossmatch request={r} />}
        {!!r.crossmatches?.length && (
          <Card title="Cross-match history">
            <ul className="space-y-1">
              {r.crossmatches.map((c, i) => (
                <li key={i}><span className="font-mono">{c.unitNumber}</span> · <Badge tone={c.compatible ? 'green' : 'red'}>{c.compatible ? 'compatible' : 'incompatible'}</Badge> · {c.by}, {dateTime(c.at)}</li>
              ))}
            </ul>
          </Card>
        )}
        {r.status === 'OPEN' && (can('bb.request') || can('bb.issue')) && <Button variant="danger" onClick={cancel}>Cancel request</Button>}
      </div>
    </>
  )
}

function Crossmatch({ request }: { request: R }) {
  const qc = useQueryClient()
  const stock = useQuery({ queryKey: ['blood-units', request.facilityId], queryFn: () => api<Schemas['BloodUnitView'][]>(`/blood-bank/units?facilityId=${request.facilityId}`) })
  const units = (stock.data ?? []).filter((u) => u.component === request.component && u.status === 'AVAILABLE' && !u.expired)
  const [unitId, setUnitId] = useState('')
  const [group, setGroup] = useState('')
  const [result, setResult] = useState('')
  const save = useMutation({
    mutationFn: () => api(`/blood-bank/requests/${request.id}/crossmatch`, { method: 'POST', body: {
      unitId, patientAbo: group.slice(0, -1), patientRh: group.endsWith('+') ? 'POSITIVE' : 'NEGATIVE', compatible: result === 'YES' } }),
    onSuccess: () => { setUnitId(''); setResult('') },
    onSettled: () => ['blood-request', 'blood-units'].forEach((k) => qc.invalidateQueries({ queryKey: [k] })),
  })

  return (
    <Card title="Cross-match a unit">
      <form className="flex flex-wrap items-end gap-3" onSubmit={(e) => { e.preventDefault(); save.mutate() }}>
        <Field label="Unit"><Select required value={unitId} onChange={(e) => setUnitId(e.target.value)}>
          <option value="">Choose…</option>
          {units.map((u) => <option key={u.id} value={u.id}>{u.unitNumber} · {u.group}</option>)}
        </Select></Field>
        {/* Typed from the sample tested now, never filled in from an earlier record. */}
        <Field label="Group found on the patient's sample"><Select required value={group} onChange={(e) => setGroup(e.target.value)}>
          <option value="">Choose…</option>
          {['O+', 'O-', 'A+', 'A-', 'B+', 'B-', 'AB+', 'AB-'].map((g) => <option key={g} value={g}>{words(g)}</option>)}
        </Select></Field>
        <Field label="Result"><Select required value={result} onChange={(e) => setResult(e.target.value)}>
          <option value="">Choose…</option><option value="YES">Compatible</option><option value="NO">Incompatible</option>
        </Select></Field>
        <Button type="submit" variant="secondary" disabled={save.isPending}>Save cross-match</Button>
      </form>
      {units.length === 0 && <p className="mt-2 text-slate-500">No unit of this component is available.</p>}
      <ErrorNote error={save.error} />
    </Card>
  )
}
