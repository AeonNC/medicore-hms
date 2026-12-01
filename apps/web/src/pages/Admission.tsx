import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { api, ApiError, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import PatientBanner from '../PatientBanner'
import { dateTime, printSlip, todayISO, useFreeBeds } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, Select, Skeleton, Table } from '../ui'
import Nursing from './Nursing'
import StartClaim from './StartClaim'

type A = Schemas['AdmissionView']

/** One hospital stay: medication record, bed moves and discharge. Vitals, rounds and prescriptions are on the visit page. */
export default function Admission() {
  const { id } = useParams()
  const { can } = useAuth()
  const admission = useQuery({ queryKey: ['admission', id], queryFn: () => api<A>(`/inpatient/admissions/${id}`) })
  const patientId = admission.data?.patient?.id
  const patient = useQuery({
    queryKey: ['patient', patientId],
    enabled: !!patientId,
    queryFn: () => api<Schemas['PatientView']>(`/patients/${patientId}`),
  })

  if (admission.isLoading) return <Skeleton />
  if (!admission.data) return <ErrorNote error={admission.error} />
  const a = admission.data
  const admitted = a.status === 'ADMITTED'

  return (
    <>
      {patient.data && <PatientBanner patient={patient.data} />}
      <div className="mb-4 flex flex-wrap items-center gap-3">
        <Badge tone={admitted ? 'amber' : a.status === 'CANCELLED' ? 'red' : 'green'}>{admitted ? 'Admitted' : a.status === 'CANCELLED' ? 'Cancelled' : 'Discharged'}</Badge>
        {admitted && can('admission.manage') && <CancelAdmission admissionId={a.id!} />}
        <span className="font-mono">{a.admissionNumber}</span>
        <span>{a.wardName} · bed <b>{a.bedCode}</b></span>
        <span className="text-slate-600">under {a.doctorName} since {dateTime(a.admittedAt)} · {a.reason}</span>
        {can('encounter.read') && (
          <Link className="font-medium text-brand-700 hover:underline" to={`/encounters/${a.encounterId}`}>Vitals, rounds notes &amp; prescriptions</Link>
        )}
      </div>
      {can('billing.create') && <NightCharges admissionId={a.id!} />}
      {can('insurance.manage') && a.patient?.id && <StartClaim patientId={a.patient.id} />}
      <div className="space-y-6">
        {can('encounter.read') && <Mar admission={a} canWrite={admitted && can('mar.write')} />}
        {can('encounter.read') && <Nursing admissionId={a.id!} canWrite={admitted && can('mar.write')} />}
        <div className="grid gap-6 lg:grid-cols-2">
          <Beds admission={a} canMove={admitted && can('admission.manage')} />
          {can('encounter.read') && <Discharge key={a.status} admission={a} canWrite={admitted && can('discharge.write')} />}
        </div>
      </div>
    </>
  )
}

/** Discharge bills the bed by itself; this raises an interim bill for the nights that have already ended. */
function NightCharges({ admissionId }: { admissionId: string }) {
  const bill = useMutation({
    mutationFn: () => api<Schemas['BedChargeView']>(`/inpatient/admissions/${admissionId}/charges`, { method: 'POST' }),
  })
  const r = bill.data
  return (
    <div className="mb-4 flex flex-wrap items-center gap-3">
      <Button variant="secondary" disabled={bill.isPending} onClick={() => bill.mutate()}>Bill bed nights so far</Button>
      {r && (
        <span role="status">
          {r.billId ? <><Link className="text-brand-700 underline" to={`/bills/${r.billId}`}>Draft bill</Link> for {r.nights} night(s).</> : 'Nothing billed.'}
          {!!r.unpricedNights && ` ${r.unpricedNights} night(s) are in a ward with no daily rate.`}
        </span>
      )}
      <ErrorNote error={bill.error} />
    </div>
  )
}

function CancelAdmission({ admissionId }: { admissionId: string }) {
  const qc = useQueryClient()
  const cancel = useMutation({
    mutationFn: (reason: string) => api(`/inpatient/admissions/${admissionId}/cancel`, { method: 'POST', body: { reason } }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['admission', admissionId] }),
  })
  return (
    <>
      <Button variant="danger" onClick={() => {
        const reason = prompt('Why was this admission a mistake?')?.trim()
        if (reason) cancel.mutate(reason)
      }}>Cancel this admission</Button>
      <ErrorNote error={cancel.error} />
    </>
  )
}

function Mar({ admission, canWrite }: { admission: A; canWrite: boolean }) {
  const qc = useQueryClient()
  const key = ['mar', admission.id]
  const base = `/inpatient/admissions/${admission.id}/mar`
  const mar = useQuery({ queryKey: key, queryFn: () => api<Schemas['MarLine'][]>(base) })
  const write = useMutation({
    mutationFn: ({ path, body }: { path: string; body: unknown }) => api<Schemas['MarLine'][]>(base + path, { method: 'POST', body }),
    onSuccess: (lines) => qc.setQueryData(key, lines),
  })
  const chart = (l: Schemas['MarLine'], status: string) => {
    let note: string | null = null
    if (status !== 'GIVEN' || l.frequency === 'SOS') {
      note = prompt(status === 'GIVEN' ? `Why is ${l.drugName} being given now?` : `Why was ${l.drugName} not given?`)
      if (!note?.trim()) return
    } else if (!confirm(`Record ${l.drugName} ${l.dose} (${l.route}) as given now?`)) return
    const body = { prescriptionId: l.prescriptionId, line: l.line, status, note }
    // The server decides what is controlled; if it asks for a witness, the same dose is held until one signs.
    write.mutate({ path: '', body }, { onError: (e) => e instanceof ApiError && e.code === 'WITNESS_REQUIRED' && setPending({ body, name: l.drugName! }) })
  }
  const [pending, setPending] = useState<{ body: object; name: string }>()
  const [witness, setWitness] = useState({ username: '', password: '' })
  const sign = () => write.mutate({ path: '', body: { ...pending!.body, witness } }, {
    onSuccess: () => { setPending(undefined); setWitness({ username: '', password: '' }) },
    onError: () => setWitness((w) => ({ ...w, password: '' })),
  })
  const strike = (recordId: string) => {
    const reason = prompt('What is wrong with this entry? It stays visible, struck through.')
    if (reason?.trim()) write.mutate({ path: `/${recordId}/error`, body: { reason } })
  }

  return (
    <Card title="Medication record">
      <ErrorNote error={mar.error ?? write.error} />
      {pending && (
        <form className="mb-4 flex flex-wrap items-end gap-2 rounded-lg bg-amber-50 p-3 ring-1 ring-amber-200" onSubmit={(e) => { e.preventDefault(); sign() }}>
          <p className="w-full font-medium text-amber-900">{pending.name} is a controlled drug: a second person signs with their own password.</p>
          <Field label="Witness username"><Input autoComplete="off" value={witness.username} onChange={(e) => setWitness({ ...witness, username: e.target.value })} /></Field>
          <Field label="Witness password"><Input type="password" autoComplete="off" value={witness.password} onChange={(e) => setWitness({ ...witness, password: e.target.value })} /></Field>
          <Button type="submit" disabled={!witness.username || !witness.password || write.isPending}>Record with witness</Button>
          <Button type="button" variant="secondary" onClick={() => setPending(undefined)}>Cancel</Button>
        </form>
      )}
      <Table head={['Medicine', 'Order', 'Today', 'History', '']} empty={mar.data?.length === 0}>
        {mar.data?.map((l) => (
          <tr key={`${l.prescriptionId}-${l.line}`} className="align-top">
            <td className="font-medium">
              {l.drugName} {l.strength}
              {l.instructions && <div className="text-sm font-normal text-slate-500">{l.instructions}</div>}
              {l.cancelled && <Badge tone="red">cancelled</Badge>}
              {!l.cancelled && l.courseComplete && <Badge>course complete</Badge>}
            </td>
            <td>{l.dose} {l.route} {l.frequency}</td>
            <td>{l.givenToday} given</td>
            <td>
              <ul className="space-y-1 text-sm">
                {l.records?.map((r) => (
                  <li key={r.id}>
                    <span className={r.errorReason ? 'text-slate-400 line-through' : ''}>
                      <Badge tone={r.status === 'GIVEN' ? 'green' : 'amber'}>{r.status?.replace('_', ' ')}</Badge>{' '}
                      {dateTime(r.administeredAt)} · {r.nurseName}{r.witnessName && ` · witness ${r.witnessName}`}{r.note && ` · ${r.note}`}
                    </span>
                    {r.errorReason ? <span className="ml-1 text-slate-500">entered in error: {r.errorReason}</span>
                      : canWrite && <button type="button" className="ml-2 min-h-11 text-brand-700 hover:underline" onClick={() => strike(r.id!)}>Mark as error</button>}
                  </li>
                ))}
              </ul>
            </td>
            <td>
              {canWrite && !l.cancelled && (
                <div className="flex flex-wrap justify-end gap-2">
                  {!l.courseComplete && <Button onClick={() => chart(l, 'GIVEN')} aria-label={`Give ${l.drugName}`}>Given</Button>}
                  <Button variant="secondary" onClick={() => chart(l, 'HELD')}>Held</Button>
                  <Button variant="secondary" onClick={() => chart(l, 'REFUSED')}>Refused</Button>
                  <Button variant="secondary" onClick={() => chart(l, 'NOT_AVAILABLE')}>No stock</Button>
                </div>
              )}
            </td>
          </tr>
        ))}
      </Table>
    </Card>
  )
}

function Beds({ admission, canMove }: { admission: A; canMove: boolean }) {
  const qc = useQueryClient()
  const beds = useFreeBeds()
  const [form, setForm] = useState({ bedId: '', reason: '' })
  const move = useMutation({
    mutationFn: () => api<A>(`/inpatient/admissions/${admission.id}/transfer`, { method: 'POST', body: form }),
    onSuccess: (a) => {
      qc.setQueryData(['admission', admission.id], a)
      qc.invalidateQueries({ queryKey: ['admissions'] })
      setForm({ bedId: '', reason: '' })
    },
    onSettled: () => qc.invalidateQueries({ queryKey: ['wards'] }),
  })

  return (
    <Card title="Beds">
      <ul className="mb-4 space-y-1 text-sm">
        {admission.stays?.map((s, i) => (
          <li key={i}>
            <b>{s.bedCode}</b> {s.wardName} · {dateTime(s.fromAt)}{s.toAt ? ` to ${dateTime(s.toAt)}` : ' · current'}
            {s.reason && ` · ${s.reason}`}
          </li>
        ))}
      </ul>
      {canMove && (
        <form className="space-y-3" onSubmit={(e) => { e.preventDefault(); move.mutate() }}>
          <Field label="Move to bed">
            <Select value={form.bedId} onChange={(e) => setForm({ ...form, bedId: e.target.value })}>
              <option value="">Choose…</option>
              {beds.map((b) => <option key={b.id} value={b.id}>{b.label}</option>)}
            </Select>
          </Field>
          <Field label="Reason for move"><Input value={form.reason} onChange={(e) => setForm({ ...form, reason: e.target.value })} /></Field>
          <ErrorNote error={move.error} />
          <Button type="submit" variant="secondary" disabled={!form.bedId || !form.reason.trim() || move.isPending}>Transfer</Button>
        </form>
      )}
    </Card>
  )
}

const SECTIONS = [
  ['diagnosisSummary', 'Diagnosis'], ['courseInHospital', 'Course in hospital'],
  ['conditionAtDischarge', 'Condition at discharge'], ['advice', 'Advice and medicines to take home'],
] as const
const OUTCOMES = ['ROUTINE', 'AGAINST_ADVICE', 'REFERRED', 'DECEASED']

function Discharge({ admission, canWrite }: { admission: A; canWrite: boolean }) {
  const qc = useQueryClient()
  const saved = admission.summary
  const [form, setForm] = useState<Record<string, string>>(() => ({
    outcome: saved?.outcome ?? 'ROUTINE', followUpOn: saved?.followUpOn ?? '',
    ...Object.fromEntries(SECTIONS.map(([k]) => [k, saved?.[k] ?? ''])),
  }))
  const body = () => Object.fromEntries(Object.entries(form).map(([k, v]) => [k, v.trim() || null]))
  const base = `/inpatient/admissions/${admission.id}`
  const submit = useMutation({
    mutationFn: async (discharge: boolean) => {
      const draft = await api<A>(`${base}/discharge-summary`, { method: 'PUT', body: body() })
      return discharge ? api<A>(`${base}/discharge`, { method: 'POST' }) : draft
    },
    onSuccess: (a) => {
      qc.setQueryData(['admission', admission.id], a)
      qc.invalidateQueries({ queryKey: ['admissions'] })
    },
  })

  if (!canWrite) {
    return (
      <Card title="Discharge summary" actions={admission.status === 'DISCHARGED' && saved && (
        <Button variant="secondary" onClick={() => printSummary(admission)}>Print</Button>
      )}>
        {!saved ? <p className="text-slate-500">Not written yet.</p> : (
          <dl className="space-y-2 text-sm">
            <div><dt className="text-slate-500">Outcome</dt><dd>{saved.outcome?.replaceAll('_', ' ')}</dd></div>
            {SECTIONS.map(([k, label]) => <div key={k}><dt className="text-slate-500">{label}</dt><dd className="whitespace-pre-wrap">{saved[k] || '—'}</dd></div>)}
            <div><dt className="text-slate-500">Follow-up</dt><dd>{saved.followUpOn ?? 'None planned'}</dd></div>
            <div className="text-slate-500">{saved.signedByName ? `Signed by ${saved.signedByName}, ${dateTime(saved.signedAt)}` : 'Draft, not signed'}</div>
          </dl>
        )}
      </Card>
    )
  }

  return (
    <Card title="Discharge summary">
      <form className="space-y-3" onSubmit={(e) => { e.preventDefault(); submit.mutate(false) }}>
        <Field label="Outcome">
          <Select value={form.outcome} onChange={(e) => setForm({ ...form, outcome: e.target.value })}>
            {OUTCOMES.map((o) => <option key={o} value={o}>{o.replaceAll('_', ' ')}</option>)}
          </Select>
        </Field>
        {SECTIONS.map(([k, label]) => (
          <Field key={k} label={label}>
            <textarea rows={2} className="w-full rounded-lg border border-slate-300 p-3" value={form[k]}
                      onChange={(e) => setForm({ ...form, [k]: e.target.value })} />
          </Field>
        ))}
        <Field label="Follow-up date"><Input type="date" min={todayISO()} value={form.followUpOn} onChange={(e) => setForm({ ...form, followUpOn: e.target.value })} /></Field>
        <ErrorNote error={submit.error} />
        <div className="flex gap-3">
          <Button type="submit" variant="secondary" disabled={submit.isPending}>Save draft</Button>
          <Button type="button" disabled={submit.isPending} onClick={() => {
            if (confirm('Sign the summary and discharge the patient? This cannot be undone.')) submit.mutate(true)
          }}>Sign &amp; discharge</Button>
        </div>
      </form>
    </Card>
  )
}

function printSummary(a: A) {
  const s = a.summary!
  printSlip([
    ['MediCore HMS · Discharge summary', 'font-weight:700;font-size:16px'],
    [`${a.patient?.name} · ${a.patient?.mrn} · ${a.admissionNumber}`],
    [`${dateTime(a.admittedAt)} to ${dateTime(a.dischargedAt)} · ${a.doctorName}`, 'margin-bottom:8px'],
    [`Outcome: ${s.outcome?.replaceAll('_', ' ')}`],
    ...SECTIONS.map(([k, label]): [string, string] => [`${label}: ${s[k] || '—'}`, 'margin:6px 0;white-space:pre-wrap']),
    [`Follow-up: ${s.followUpOn ?? 'none planned'}`],
    [`Signed: ${s.signedByName}`, 'margin-top:16px'],
  ])
}
