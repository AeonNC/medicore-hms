import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, apiRaw, type Schemas } from '../api/client'
import { dateTime, day, todayISO } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'
import { words } from '../words'

const KINDS: Record<string, string> = {
  ACCESS: 'To see their data', CORRECTION: 'To correct their data', ERASURE: 'To erase their data', WITHDRAWAL: 'To withdraw consent', COMPLAINT: 'A complaint',
}
const DATA_KINDS = ['NAMES', 'PHONE_NUMBERS', 'ADDRESSES', 'IDENTIFIERS', 'MEDICAL_RECORDS', 'BILLS', 'LOGIN_DETAILS']

/** The data protection officer's desk: patients' requests about their data, and the register of breaches. */
export default function Privacy() {
  return (
    <>
      <PageTitle>Privacy</PageTitle>
      <div className="space-y-6">
        <Requests />
        <Incidents />
      </div>
    </>
  )
}

function Requests() {
  const qc = useQueryClient()
  const list = useQuery({ queryKey: ['privacy-requests'], queryFn: () => api<Schemas['PrivacyRequestView'][]>('/privacy/requests') })
  const [form, setForm] = useState({ mrn: '', kind: 'ACCESS', receivedOn: todayISO(), details: '' })
  const done = () => qc.invalidateQueries({ queryKey: ['privacy-requests'] })
  const log = useMutation({
    mutationFn: async () => {
      let patientId: string | null = null
      if (form.mrn) {
        const [found] = await api<Schemas['PatientSummary'][]>('/patients/search', { method: 'POST', body: { query: form.mrn.trim() } })
        if (!found) throw new Error('No patient with that number')
        patientId = found.id!
      }
      return api('/privacy/requests', { method: 'POST', body: { patientId, kind: form.kind, receivedOn: form.receivedOn, details: form.details } })
    },
    onSuccess: () => { setForm({ ...form, mrn: '', details: '' }); void done() },
  })
  const step = useMutation({
    mutationFn: ({ id, status, note }: { id: string; status: string; note?: string }) =>
      api(`/privacy/requests/${id}/status`, { method: 'POST', body: { status, note } }),
    onSuccess: done,
  })
  const restrict = useMutation({
    mutationFn: (id: string) => api<Schemas['ErasureResult']>(`/privacy/requests/${id}/restrict`, { method: 'POST' }),
    onSuccess: (r) => alert(`The record is restricted. ${r.messagesRemoved} recorded messages removed${r.portalAccessRemoved ? ' and portal access removed' : ''}.`),
  })
  const copy = useMutation({
    mutationFn: async (id: string) => {
      const text = await (await apiRaw(`/privacy/requests/${id}/export`)).text()
      const link = document.createElement('a')
      link.href = URL.createObjectURL(new Blob([text], { type: 'application/json' }))
      link.download = 'patient-data.json'
      link.click()
      URL.revokeObjectURL(link.href)
    },
  })
  const close = (id: string, status: string) => {
    const note = prompt(status === 'COMPLETED' ? 'What was done?' : 'Why was the request refused?')
    if (note) step.mutate({ id, status, note })
  }

  return (
    <Card title="Patients' requests about their data">
      <form className="mb-4 grid items-end gap-3 sm:grid-cols-4" onSubmit={(e) => { e.preventDefault(); log.mutate() }}>
        <Field label="Patient hospital number (if known)"><Input value={form.mrn} onChange={(e) => setForm({ ...form, mrn: e.target.value.toUpperCase() })} /></Field>
        <Field label="They asked">
          <Select value={form.kind} onChange={(e) => setForm({ ...form, kind: e.target.value })}>
            {Object.entries(KINDS).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
          </Select>
        </Field>
        <Field label="Received on"><Input required type="date" max={todayISO()} value={form.receivedOn} onChange={(e) => setForm({ ...form, receivedOn: e.target.value })} /></Field>
        <Field label="Details"><Input value={form.details} onChange={(e) => setForm({ ...form, details: e.target.value })} /></Field>
        <Button type="submit" disabled={log.isPending}>Log request</Button>
      </form>
      <ErrorNote error={list.error ?? log.error ?? step.error ?? restrict.error ?? copy.error} />
      {list.isLoading ? <Skeleton /> : (
        <Table head={['Who and what', 'Due', 'Status', '']} empty={list.data?.length === 0}>
          {list.data?.map((r) => {
            const open = r.status === 'RECEIVED' || r.status === 'IN_PROGRESS'
            return (
              <tr key={r.id}>
                <td className="font-medium">{r.patientName ?? 'Not linked to a patient'}{r.mrn && <span className="font-normal text-slate-500"> {r.mrn}</span>}
                  <div className="text-sm font-normal text-slate-500">{KINDS[r.kind!]}{r.details && ` · ${r.details}`}</div></td>
                <td>{day(r.dueOn)} {r.overdue && <Badge tone="red">Overdue</Badge>}</td>
                <td><Badge tone={open ? 'amber' : 'green'}>{words(r.status!)}</Badge>{r.outcomeNote && <div className="text-sm text-slate-500">{r.outcomeNote}</div>}</td>
                <td>
                  {open && (
                    <div className="flex flex-wrap justify-end gap-2">
                      {r.kind === 'ACCESS' && r.patientId && <Button variant="secondary" onClick={() => copy.mutate(r.id!)}>Download their data</Button>}
                      {r.kind === 'ERASURE' && r.patientId && <Button variant="danger" onClick={() => confirm('Restrict this record and remove portal access and recorded messages?') && restrict.mutate(r.id!)}>Restrict the record</Button>}
                      {r.status === 'RECEIVED' && <Button variant="secondary" onClick={() => step.mutate({ id: r.id!, status: 'IN_PROGRESS' })}>Start</Button>}
                      <Button onClick={() => close(r.id!, 'COMPLETED')}>Complete</Button>
                      <Button variant="secondary" onClick={() => close(r.id!, 'REFUSED')}>Refuse</Button>
                    </div>
                  )}
                </td>
              </tr>
            )
          })}
        </Table>
      )}
      <p className="mt-3 text-sm text-slate-500">
        Medical records must be kept for a period set by law, so a request to erase them restricts the record instead. Confirm the rules with your legal adviser.
      </p>
    </Card>
  )
}

function Incidents() {
  const qc = useQueryClient()
  const list = useQuery({ queryKey: ['incidents'], queryFn: () => api<Schemas['IncidentView'][]>('/privacy/incidents') })
  const [form, setForm] = useState({ description: '', detectedAt: '', peopleAffected: '', contained: false, kinds: [] as string[] })
  const done = () => qc.invalidateQueries({ queryKey: ['incidents'] })
  const report = useMutation({
    mutationFn: () => api('/privacy/incidents', {
      method: 'POST',
      body: { description: form.description, detectedAt: new Date(form.detectedAt).toISOString(), dataKinds: form.kinds,
        peopleAffected: form.peopleAffected === '' ? null : Number(form.peopleAffected), contained: form.contained },
    }),
    onSuccess: () => { setForm({ description: '', detectedAt: '', peopleAffected: '', contained: false, kinds: [] }); void done() },
  })
  const act = useMutation({ mutationFn: ({ id, path, body }: { id: string; path: string; body?: unknown }) => api(`/privacy/incidents/${id}/${path}`, { method: 'POST', body: body ?? {} }), onSuccess: done })
  const assess = (id: string) => {
    const needed = confirm('Must the Data Protection Board and the people affected be told? OK for yes, Cancel for no.')
    const reason = needed ? undefined : prompt('Why does nobody need to be told?') ?? ''
    if (needed || reason) act.mutate({ id, path: 'assess', body: { noticeRequired: needed, reason } })
  }

  return (
    <Card title="Personal data breaches">
      <form className="mb-4 grid items-end gap-3 sm:grid-cols-3" onSubmit={(e) => { e.preventDefault(); report.mutate() }}>
        <div className="sm:col-span-2"><Field label="What happened"><Input required pattern=".*\S.*" value={form.description} onChange={(e) => setForm({ ...form, description: e.target.value })} /></Field></div>
        <Field label="Found at"><Input required type="datetime-local" max={new Date().toISOString().slice(0, 16)} value={form.detectedAt} onChange={(e) => setForm({ ...form, detectedAt: e.target.value })} /></Field>
        <Field label="People affected (if known)"><Input type="number" min={0} value={form.peopleAffected} onChange={(e) => setForm({ ...form, peopleAffected: e.target.value })} /></Field>
        <fieldset className="sm:col-span-2">
          <legend className="mb-1 text-sm font-medium text-slate-700">What kind of data</legend>
          <div className="flex flex-wrap gap-2">
            {DATA_KINDS.map((k) => (
              <label key={k} className="flex h-11 items-center gap-2 rounded-lg px-3 ring-1 ring-slate-300 has-checked:bg-brand-50 has-checked:ring-brand-600">
                <input type="checkbox" checked={form.kinds.includes(k)} onChange={(e) => setForm({ ...form, kinds: e.target.checked ? [...form.kinds, k] : form.kinds.filter((x) => x !== k) })} /> {words(k)}
              </label>
            ))}
          </div>
        </fieldset>
        <label className="flex h-11 items-center gap-2"><input type="checkbox" checked={form.contained} onChange={(e) => setForm({ ...form, contained: e.target.checked })} /> It is contained</label>
        <Button type="submit" disabled={report.isPending}>Record breach</Button>
      </form>
      <ErrorNote error={list.error ?? report.error ?? act.error} />
      {list.isLoading ? <Skeleton /> : (
        <Table head={['What happened', 'Found', 'Told', 'Status', '']} empty={list.data?.length === 0}>
          {list.data?.map((i) => (
            <tr key={i.id}>
              <td className="font-medium">{i.description}<div className="text-sm font-normal text-slate-500">
                {i.peopleAffected != null && `${i.peopleAffected} people · `}{i.dataKinds?.map(words).join(', ')}{i.contained ? ' · contained' : ''}</div></td>
              <td>{dateTime(i.detectedAt)}<div className="text-sm text-slate-500">Tell by {dateTime(i.noticeDeadline)}</div>{i.overdue && <Badge tone="red">Overdue</Badge>}</td>
              <td className="text-sm">
                {i.noticeRequired === false ? <span className="text-slate-500">No notice needed: {i.noticeReason}</span> : (<>
                  Board: {i.boardNotifiedAt ? dateTime(i.boardNotifiedAt) : 'not yet'}<br />People: {i.peopleNotifiedAt ? dateTime(i.peopleNotifiedAt) : 'not yet'}</>)}
              </td>
              <td><Badge tone={i.status === 'CLOSED' ? 'green' : 'amber'}>{words(i.status!)}</Badge></td>
              <td>
                {i.status !== 'CLOSED' && (
                  <div className="flex flex-wrap justify-end gap-2">
                    {i.status === 'REPORTED' && <Button onClick={() => assess(i.id!)}>Assess</Button>}
                    {i.status === 'ASSESSED' && i.noticeRequired && !i.boardNotifiedAt && <Button variant="secondary" onClick={() => act.mutate({ id: i.id!, path: 'notify-board' })}>Board told</Button>}
                    {i.status === 'ASSESSED' && i.noticeRequired && !i.peopleNotifiedAt && <Button variant="secondary" onClick={() => act.mutate({ id: i.id!, path: 'notify-people' })}>People told</Button>}
                    {i.status === 'ASSESSED' && <Button onClick={() => act.mutate({ id: i.id!, path: 'close', body: { note: prompt('Closing note (optional)') ?? '' } })}>Close</Button>}
                  </div>
                )}
              </td>
            </tr>
          ))}
        </Table>
      )}
      <p className="mt-3 text-sm text-slate-500">
        The Board and the people affected are told by you, outside this system; record here when it was done. The deadline shown is the hospital's default.
      </p>
    </Card>
  )
}
