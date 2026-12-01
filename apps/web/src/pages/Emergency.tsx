import { words } from '../words'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { ageSex, time, useDoctors, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

type V = Schemas['EmergencyVisitView']

const CATEGORIES: Record<string, string> = { IMMEDIATE: 'Immediate', VERY_URGENT: 'Very urgent', URGENT: 'Urgent', STANDARD: 'Standard', NON_URGENT: 'Not urgent' }
const OUTCOMES: Record<string, string> = { DISCHARGED: 'Discharged', ADMITTED: 'Admitted', TRANSFERRED: 'Transferred', LEFT_BEFORE_COMPLETION: 'Left before treatment ended', DECEASED: 'Died' }
const tone = (c?: string) => (c === 'IMMEDIATE' || c === 'VERY_URGENT' ? 'red' : c === 'URGENT' || !c ? 'amber' : 'green')

/** Emergency tracking board: who is here, how urgent, and how each visit ended. */
export default function Emergency() {
  const { can } = useAuth()
  const qc = useQueryClient()
  const facilityId = useFacilityId()
  const board = useQuery({
    queryKey: ['emergency', facilityId],
    enabled: !!facilityId,
    refetchInterval: 10_000,
    queryFn: () => api<V[]>(`/emergency/visits?facilityId=${facilityId}`),
  })
  const act = useMutation({
    mutationFn: ({ id, step, body }: { id: string; step: string; body: unknown }) => api<V>(`/emergency/visits/${id}/${step}`, { method: 'POST', body }),
    onSettled: () => qc.invalidateQueries({ queryKey: ['emergency'] }),
  })
  const close = (v: V, outcome: string) => {
    const note = prompt(`${OUTCOMES[outcome]}: note for the record`)?.trim()
    if (note) act.mutate({ id: v.id!, step: 'close', body: { outcome, note } })
  }
  const identify = async (v: V) => {
    const query = prompt('MRN of the existing record of this patient')?.trim()
    if (!query) return
    const found = await api<Schemas['PatientSummary'][]>('/patients/search', { method: 'POST', body: { query } })
    if (found.length !== 1) return alert('No single record found for that MRN.')
    if (confirm(`Match to ${found[0].name} (${found[0].mrn})? Known allergies are copied; the records stay separate.`)) {
      act.mutate({ id: v.id!, step: 'identify', body: { patientId: found[0].id } })
    }
  }

  return (
    <>
      <PageTitle>Emergency</PageTitle>
      <div className="space-y-6">
        {can('emergency.register') && <Arrival facilityId={facilityId} />}
        <Card title="Tracking board">
          <ErrorNote error={board.error ?? act.error} />
          {board.isLoading ? <Skeleton /> : (
            <Table head={['Urgency', 'Patient', 'Complaint', 'Arrived', 'Doctor', 'Where', '']} empty={board.data?.length === 0}>
              {board.data?.map((v) => (
                <tr key={v.id}>
                  <td><Badge tone={tone(v.category)}>{v.category ? CATEGORIES[v.category] : 'Not triaged'}</Badge></td>
                  <td>
                    {can('encounter.read') ? <Link className="font-medium text-brand-700 underline" to={`/encounters/${v.encounterId}`}>{v.patient?.name}</Link> : <span className="font-medium">{v.patient?.name}</span>}
                    <div className="text-sm text-slate-500">{v.patient && ageSex(v.patient)} · <span className="font-mono">{v.patient?.mrn}</span></div>
                    {v.matchedTo && <div className="text-sm text-slate-600">Same person as {v.matchedTo.name} · {v.matchedTo.mrn}</div>}
                  </td>
                  <td>{v.complaint}{v.description && <div className="text-sm text-slate-500">{v.description}</div>}</td>
                  <td>{time(v.arrivedAt)}<div className="text-sm text-slate-500">{v.arrivalMode?.toLowerCase().replace('_', ' ')}</div></td>
                  <td>{v.doctorName}</td>
                  <td>{v.status === 'CLOSED' ? OUTCOMES[v.outcome!] : v.status === 'IN_TREATMENT' ? v.bay || 'In treatment' : 'Waiting'}
                    {v.outcomeNote && <div className="text-sm text-slate-500">{v.outcomeNote}</div>}</td>
                  <td className="space-y-2">
                    {v.status !== 'CLOSED' && can('emergency.triage') && (
                      <>
                        <Select aria-label={`Urgency of ${v.patient?.name}`} value={v.category ?? ''} onChange={(e) => act.mutate({ id: v.id!, step: 'triage', body: { category: e.target.value } })}>
                          <option value="" disabled>Set urgency…</option>
                          {Object.entries(CATEGORIES).map(([k, label]) => <option key={k} value={k}>{label}</option>)}
                        </Select>
                        {v.status === 'WAITING' && <Button variant="secondary" onClick={() => {
                          const bay = prompt('Which bay or room?')
                          if (bay !== null) act.mutate({ id: v.id!, step: 'start', body: { bay: bay.trim() || null } })
                        }}>Start treatment</Button>}
                      </>
                    )}
                    {v.status !== 'CLOSED' && can('emergency.close') && (
                      <Select aria-label={`Outcome for ${v.patient?.name}`} value="" onChange={(e) => close(v, e.target.value)}>
                        <option value="" disabled>Record outcome…</option>
                        {Object.entries(OUTCOMES).map(([k, label]) => <option key={k} value={k}>{label}</option>)}
                      </Select>
                    )}
                    {v.unidentified && !v.matchedTo && can('emergency.register') && <Button variant="secondary" onClick={() => identify(v)}>Match to a record</Button>}
                  </td>
                </tr>
              ))}
            </Table>
          )}
        </Card>
      </div>
    </>
  )
}

const blank = { doctorId: '', arrivalMode: 'WALK_IN', complaint: '', sex: 'UNKNOWN', ageYears: '', description: '' }

function Arrival({ facilityId }: { facilityId?: string }) {
  const qc = useQueryClient()
  const doctors = useDoctors()
  const [form, setForm] = useState(blank)
  const [unknown, setUnknown] = useState(false)
  const [query, setQuery] = useState('')
  const [patient, setPatient] = useState<Schemas['PatientSummary']>()
  const search = useMutation({ mutationFn: () => api<Schemas['PatientSummary'][]>('/patients/search', { method: 'POST', body: { query } }) })
  const arrive = useMutation({
    mutationFn: () => api('/emergency/visits', { method: 'POST', body: {
      facilityId, doctorId: form.doctorId, arrivalMode: form.arrivalMode, complaint: form.complaint,
      ...(unknown ? { unidentified: { sex: form.sex, ageYears: Number(form.ageYears), description: form.description || null } } : { patientId: patient!.id }) } }),
    onSuccess: () => {
      setForm({ ...blank, doctorId: form.doctorId })
      setPatient(undefined)
      setQuery('')
      search.reset()
      qc.invalidateQueries({ queryKey: ['emergency'] })
    },
  })
  const f = (k: keyof typeof blank) => ({ value: form[k], onChange: (e: { target: { value: string } }) => setForm({ ...form, [k]: e.target.value }) })
  const ready = form.doctorId && form.complaint.trim() && (unknown ? form.ageYears !== '' : !!patient)

  return (
    <Card title="New arrival">
      <label className="mb-3 flex min-h-11 items-center gap-2">
        <input type="checkbox" className="size-5" checked={unknown} onChange={(e) => setUnknown(e.target.checked)} /> Patient cannot be identified
      </label>
      {!unknown && !patient && (
        <form className="mb-3" onSubmit={(e) => { e.preventDefault(); search.mutate() }}>
          <div className="flex gap-2">
            <Input placeholder="Patient MRN, mobile or name" aria-label="Find arriving patient" value={query} onChange={(e) => setQuery(e.target.value)} />
            <Button type="submit" variant="secondary" disabled={query.trim().length < 2}>Find</Button>
          </div>
          <ErrorNote error={search.error} />
          <ul className="mt-2 divide-y divide-slate-100">
            {search.data?.map((p) => (
              <li key={p.id} className="flex flex-wrap items-center gap-3 py-2">
                <span className="font-mono text-sm">{p.mrn}</span><span>{p.name}</span>
                <Button className="ml-auto" type="button" variant="secondary" onClick={() => setPatient(p)}>Select</Button>
              </li>
            ))}
            {search.data?.length === 0 && <li className="py-2 text-slate-500">No record. Register the patient under Patients, or mark them as unidentified.</li>}
          </ul>
        </form>
      )}
      {!unknown && patient && <p className="mb-3">{patient.name} · <span className="font-mono">{patient.mrn}</span> <Button variant="secondary" onClick={() => setPatient(undefined)}>Change</Button></p>}
      <form className="grid gap-3 sm:grid-cols-3" onSubmit={(e) => { e.preventDefault(); arrive.mutate() }}>
        {unknown && <Field label="Sex"><Select {...f('sex')}>{['UNKNOWN', 'MALE', 'FEMALE', 'OTHER'].map((s) => <option key={s} value={s}>{words(s)}</option>)}</Select></Field>}
        {unknown && <Field label="Estimated age"><Input inputMode="numeric" maxLength={3} {...f('ageYears')} /></Field>}
        {unknown && <Field label="Description (clothing, marks)"><Input {...f('description')} /></Field>}
        <Field label="Complaint"><Input {...f('complaint')} /></Field>
        <Field label="Duty doctor"><Select {...f('doctorId')}>
          <option value="">Choose doctor…</option>
          {doctors.data?.filter((d) => d.facilityId === facilityId && d.active).map((d) => <option key={d.id} value={d.id}>{d.fullName}</option>)}
        </Select></Field>
        <Field label="Arrived by"><Select {...f('arrivalMode')}>{['WALK_IN', 'AMBULANCE', 'POLICE', 'REFERRAL', 'OTHER'].map((m) => <option key={m} value={m}>{words(m)}</option>)}</Select></Field>
        <div className="sm:col-span-3"><ErrorNote error={arrive.error} /></div>
        <Button type="submit" disabled={!ready || arrive.isPending}>Register arrival</Button>
      </form>
    </Card>
  )
}
