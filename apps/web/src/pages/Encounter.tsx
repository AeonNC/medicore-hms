import { words } from '../words'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useNavigate, useParams } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import PatientBanner from '../PatientBanner'
import { HOSPITAL_TZ, todayISO } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, Select, Skeleton } from '../ui'
import { type Act, Diagnoses, Notes, Prescriptions, Referrals } from './EncounterSections'
import LabCard from './LabCard'
import ImagingCard from './ImagingCard'
import SurgeryCard from './SurgeryCard'
import BloodCard from './BloodCard'

type E = Schemas['EncounterView']

/** One OPD visit: triage and vitals for nurses; notes, diagnoses, prescriptions, referrals and finishing for doctors. */
export default function Encounter() {
  const { id } = useParams()
  const { can } = useAuth()
  const qc = useQueryClient()
  const encounter = useQuery({ queryKey: ['encounter', id], queryFn: () => api<E>(`/encounters/${id}`) })
  const patientId = encounter.data?.patient?.id
  const patient = useQuery({
    queryKey: ['patient', patientId],
    enabled: !!patientId,
    queryFn: () => api<Schemas['PatientView']>(`/patients/${patientId}`),
  })
  /** Every write returns the updated visit; one helper keeps the cache and errors consistent. */
  const act = useMutation({
    mutationFn: ({ path, method = 'POST', body }: { path: string; method?: string; body?: unknown }) =>
      api<E>(`/encounters/${id}${path}`, { method, body }),
    onSuccess: (e) => qc.setQueryData(['encounter', id], e),
  })

  // Sections await each write (e.g. save-then-sign); errors surface once, through act.error.
  const run: Act = (v) => act.mutateAsync(v).catch(() => undefined)

  if (encounter.isLoading) return <Skeleton />
  if (!encounter.data) return <ErrorNote error={encounter.error} />
  const e = encounter.data
  const open = e.status === 'OPEN'

  return (
    <>
      {patient.data && <PatientBanner patient={patient.data} />}
      <div className="mb-4 flex flex-wrap items-center gap-3">
        <Badge tone={open ? 'amber' : e.status === 'FINISHED' ? 'green' : 'red'}>{e.type === 'IPD' ? 'Inpatient stay' : e.type === 'EMERGENCY' ? 'Emergency visit' : 'Visit'} {e.status?.toLowerCase()}</Badge>
        <span className="text-slate-600">with {e.doctorName}</span>
        {e.chiefComplaint && <span className="text-slate-600">· {e.chiefComplaint}</span>}
      </div>
      <ErrorNote error={act.error} />
      <div className="mt-4 grid gap-6 lg:grid-cols-2">
        <Vitals e={e} canWrite={open && can('vitals.write')} act={run} />
        <Notes e={e} canWrite={can('note.write')} act={run} />
        <Diagnoses e={e} canWrite={can('diagnosis.write')} act={run} />
        <Prescriptions e={e} canWrite={open && can('prescription.write')} act={act.mutateAsync} patientName={patient.data ? `${patient.data.givenName} ${patient.data.familyName ?? ''}` : ''} />
        {can('lab.read') && <LabCard encounterId={e.id!} canOrder={open && can('lab.order')} />}
        {can('rad.read') && <ImagingCard encounterId={e.id!} canOrder={open && can('rad.order')} />}
        {can('ot.read') && <SurgeryCard encounterId={e.id!} canBook={open && can('ot.book')} />}
        {can('bb.read') && <BloodCard encounterId={e.id!} canRequest={open && can('bb.request')} />}
        <Referrals e={e} canWrite={open && can('referral.write')} act={run} />
        {can('note.write') && e.type === 'OPD' && <Finish e={e} act={act.mutateAsync} />}
      </div>
    </>
  )
}

const PRIORITIES = ['STANDARD', 'URGENT', 'IMMEDIATE']
const FIELDS: [key: string, label: string][] = [
  ['temperatureC', 'Temp °C'], ['pulseBpm', 'Pulse /min'], ['respRate', 'Resp /min'], ['systolicMmhg', 'BP systolic'],
  ['diastolicMmhg', 'BP diastolic'], ['spo2Pct', 'SpO₂ %'], ['weightKg', 'Weight kg'], ['heightCm', 'Height cm'],
]

function Vitals({ e, canWrite, act }: { e: E; canWrite: boolean; act: Act }) {
  const [priority, setPriority] = useState(e.triagePriority ?? 'STANDARD')
  const [complaint, setComplaint] = useState(e.chiefComplaint ?? '')
  const [values, setValues] = useState<Record<string, string>>({})
  const save = () => {
    const body = Object.fromEntries(Object.entries(values).filter(([, v]) => v.trim() !== '').map(([k, v]) => [k, Number(v)]))
    act({ path: '/vitals', body })
    setValues({})
  }
  const latest = e.vitals?.[0] as Record<string, unknown> | undefined
  return (
    <Card title="Triage & vitals">
      {canWrite && (
        <form className="mb-4 grid gap-3 sm:grid-cols-[10rem_1fr_auto]" onSubmit={(ev) => { ev.preventDefault(); act({ path: '/triage', body: { priority, chiefComplaint: complaint } }) }}>
          <Select value={priority} onChange={(ev) => setPriority(ev.target.value as typeof priority)} aria-label="Triage priority">
            {PRIORITIES.map((p) => <option key={p} value={p}>{words(p)}</option>)}
          </Select>
          <Input required pattern=".*\S.*" placeholder="Chief complaint" value={complaint} onChange={(ev) => setComplaint(ev.target.value)} />
          <Button type="submit" variant="secondary">Save triage</Button>
        </form>
      )}
      {latest && (
        <dl className="mb-4 grid grid-cols-2 gap-2 text-sm sm:grid-cols-4">
          {FIELDS.map(([k, label]) => (
            <div key={k} className="rounded-lg bg-slate-50 p-2"><dt className="text-slate-500">{label}</dt><dd className="text-xl font-semibold">{String(latest[k] ?? '—')}</dd></div>
          ))}
          <p className="col-span-full text-sm text-slate-500">
            Latest by {String(latest.recorderName)} at {new Date(String(latest.recordedAt)).toLocaleTimeString('en-IN', { timeZone: HOSPITAL_TZ })} · {e.vitals?.length} set(s)
          </p>
        </dl>
      )}
      {canWrite && (
        <form className="grid grid-cols-2 gap-3 sm:grid-cols-4" onSubmit={(ev) => { ev.preventDefault(); save() }}>
          {FIELDS.map(([k, label]) => (
            <Field key={k} label={label}><Input inputMode="decimal" value={values[k] ?? ''} onChange={(ev) => setValues({ ...values, [k]: ev.target.value })} /></Field>
          ))}
          <Button type="submit" className="col-span-2 sm:col-span-4" disabled={!Object.values(values).some((v) => v.trim())}>Record vitals</Button>
        </form>
      )}
    </Card>
  )
}

/** The doctor's own free slots on the follow-up date. */
function BookFollowUp({ visit }: { visit: E }) {
  const slots = useQuery({
    queryKey: ['slots', visit.doctorId, visit.followUpOn],
    retry: false,
    queryFn: () => api<Schemas['Slot'][]>(`/doctors/${visit.doctorId}/slots?date=${visit.followUpOn}`),
  })
  const [startAt, setStartAt] = useState('')
  const book = useMutation({
    mutationFn: () => api(`/encounters/${visit.id}/follow-up`, { method: 'POST', body: { startAt } }),
    onSettled: () => slots.refetch(),
  })
  const free = slots.data?.filter((s) => s.available) ?? []
  if (book.isSuccess) return <p role="status" className="mt-2 text-green-800">Follow-up appointment booked.</p>
  return (
    <div className="mt-3">
      {free.length === 0 && !slots.isLoading && <p className="text-sm text-slate-600">No free slot for this doctor on that date.</p>}
      {free.length > 0 && (
        <form className="flex flex-wrap items-center gap-2" onSubmit={(ev) => { ev.preventDefault(); book.mutate() }}>
          <Select required className="max-w-52" aria-label="Follow-up time" value={startAt} onChange={(ev) => setStartAt(ev.target.value)}>
            <option value="">Choose a time…</option>
            {free.map((s) => <option key={s.startAt} value={s.startAt}>{new Date(s.startAt!).toLocaleTimeString('en-IN', { timeZone: HOSPITAL_TZ, hour: '2-digit', minute: '2-digit' })}</option>)}
          </Select>
          <Button type="submit" variant="secondary" disabled={book.isPending}>Book follow-up</Button>
        </form>
      )}
      <ErrorNote error={book.error} />
    </div>
  )
}

function Finish({ e, act }: { e: E; act: (v: { path: string; body?: unknown }) => Promise<E> }) {
  const navigate = useNavigate()
  const [followUpOn, setFollowUpOn] = useState('')
  const [advice, setAdvice] = useState('')
  if (e.status !== 'OPEN') {
    return (
      <Card title="Visit closed">
        <p className="text-slate-700">{e.followUpOn ? `Follow-up on ${e.followUpOn}. ${e.followUpAdvice ?? ''}` : 'No follow-up planned.'}</p>
        {e.status === 'FINISHED' && e.type === 'OPD' && e.followUpOn && <BookFollowUp visit={e} />}
      </Card>
    )
  }
  const finish = async () => {
    if (!confirm('Finish this visit? Notes can still be amended afterwards, but no new orders can be added.')) return
    await act({ path: '/finish', body: { followUpOn: followUpOn || null, followUpAdvice: advice || null } })
    navigate('/consult')
  }
  return (
    <Card title="Follow-up & finish">
      <div className="grid gap-3 sm:grid-cols-2">
        <Field label="Follow-up date"><Input type="date" min={todayISO()} value={followUpOn} onChange={(ev) => setFollowUpOn(ev.target.value)} /></Field>
        <Field label="Advice"><Input value={advice} onChange={(ev) => setAdvice(ev.target.value)} /></Field>
      </div>
      <Button className="mt-4" onClick={finish}>Finish visit</Button>
    </Card>
  )
}
