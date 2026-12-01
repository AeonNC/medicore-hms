import { words } from '../words'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api, apiRaw, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { HOSPITAL_TZ, NOTICE_VERSION, printToken, time, todayISO, useDoctors } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, Select, Table } from '../ui'

type P = { patient: Schemas['PatientView'] }

function usePatientRefresh(id?: string) {
  const qc = useQueryClient()
  return () => qc.invalidateQueries({ queryKey: ['patient', id] })
}

export function Allergies({ patient }: P) {
  const { can } = useAuth()
  const refresh = usePatientRefresh(patient.id)
  const [form, setForm] = useState({ substance: '', category: 'DRUG', severity: 'MODERATE', reaction: '' })
  const add = useMutation({
    mutationFn: () => api(`/patients/${patient.id}/allergies`, { method: 'POST', body: form }),
    onSuccess: () => { setForm({ ...form, substance: '', reaction: '' }); refresh() },
  })
  const inactivate = useMutation({
    mutationFn: (allergyId: string) => api(`/patients/${patient.id}/allergies/${allergyId}/inactivate`, { method: 'POST' }),
    onSuccess: refresh,
  })
  return (
    <Card title="Allergies">
      <Table head={['Substance', 'Severity', 'Reaction', '']} empty={!patient.allergies?.length}>
        {patient.allergies?.map((a) => (
          <tr key={a.id} className={a.active ? '' : 'text-slate-400 line-through'}>
            <td>{a.substance} <span className="text-sm text-slate-500">{a.category}</span></td>
            <td><Badge tone={a.severity === 'SEVERE' ? 'red' : 'amber'}>{a.severity}</Badge></td>
            <td>{a.reaction ?? '—'}</td>
            <td className="text-right">{a.active && can('allergy.write') && (
              <Button variant="secondary" onClick={() => confirm(`Mark allergy to ${a.substance} as inactive?`) && inactivate.mutate(a.id!)}>Inactivate</Button>
            )}</td>
          </tr>
        ))}
      </Table>
      {can('allergy.write') && (
        <form className="mt-4 grid gap-3 sm:grid-cols-2" onSubmit={(e) => { e.preventDefault(); add.mutate() }}>
          <Input required pattern=".*\S.*" placeholder="Substance, e.g. Penicillin" value={form.substance} onChange={(e) => setForm({ ...form, substance: e.target.value })} />
          <Input placeholder="Reaction" value={form.reaction} onChange={(e) => setForm({ ...form, reaction: e.target.value })} />
          <Select value={form.category} onChange={(e) => setForm({ ...form, category: e.target.value })}>
            {['DRUG', 'FOOD', 'ENVIRONMENT', 'OTHER'].map((c) => <option key={c} value={c}>{words(c)}</option>)}
          </Select>
          <Select value={form.severity} onChange={(e) => setForm({ ...form, severity: e.target.value })}>
            {['MILD', 'MODERATE', 'SEVERE'].map((c) => <option key={c} value={c}>{words(c)}</option>)}
          </Select>
          <div className="sm:col-span-2"><ErrorNote error={add.error ?? inactivate.error} /></div>
          <Button type="submit" disabled={add.isPending}>Add allergy</Button>
        </form>
      )}
    </Card>
  )
}

const PURPOSES: Record<string, string> = {
  ABDM_SHARING: 'Share records via ABDM', RESEARCH: 'Use in research', SMS_WHATSAPP: 'SMS / WhatsApp updates', TELECONSULTATION: 'Teleconsultation',
}

export function Consents({ patient }: P) {
  const { can } = useAuth()
  const refresh = usePatientRefresh(patient.id)
  const [purpose, setPurpose] = useState('SMS_WHATSAPP')
  const [evidence, setEvidence] = useState('Verbal consent at registration desk')
  const record = useMutation({
    mutationFn: () => api(`/patients/${patient.id}/consents`, { method: 'POST', body: { purpose, granted: true, noticeVersion: NOTICE_VERSION, evidence } }),
    onSuccess: refresh,
  })
  const withdraw = useMutation({
    mutationFn: (id: string) => api(`/patients/${patient.id}/consents/${id}/withdraw`, { method: 'POST' }),
    onSuccess: refresh,
  })
  return (
    <Card title="Consent">
      <Table head={['Purpose', 'Status', 'Evidence', '']} empty={!patient.consents?.length}>
        {patient.consents?.map((c) => (
          <tr key={c.id}>
            <td>{PURPOSES[c.purpose!] ?? c.purpose}</td>
            <td>{c.withdrawnAt ? <Badge>Withdrawn</Badge> : <Badge tone={c.granted ? 'green' : 'red'}>{c.granted ? 'Granted' : 'Refused'}</Badge>}</td>
            <td className="text-slate-600">{c.evidence}</td>
            <td className="text-right">{!c.withdrawnAt && c.granted && can('consent.manage') && (
              <Button variant="secondary" onClick={() => confirm('Record that the patient withdrew this consent?') && withdraw.mutate(c.id!)}>Withdraw</Button>
            )}</td>
          </tr>
        ))}
      </Table>
      {can('consent.manage') && (
        <form className="mt-4 grid gap-3 sm:grid-cols-[1fr_1fr_auto]" onSubmit={(e) => { e.preventDefault(); record.mutate() }}>
          <Select value={purpose} onChange={(e) => setPurpose(e.target.value)}>
            {Object.entries(PURPOSES).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
          </Select>
          <Input value={evidence} onChange={(e) => setEvidence(e.target.value)} aria-label="How consent was captured" />
          <Button type="submit" disabled={evidence.trim().length < 3 || record.isPending}>Record consent</Button>
          <div className="sm:col-span-3"><ErrorNote error={record.error ?? withdraw.error} /></div>
        </form>
      )}
    </Card>
  )
}

export function Documents({ patientId }: { patientId: string }) {
  const { can } = useAuth()
  const qc = useQueryClient()
  const docs = useQuery({ queryKey: ['documents', patientId], queryFn: () => api<Schemas['DocumentView'][]>(`/patients/${patientId}/documents`) })
  const [title, setTitle] = useState('')
  const [category, setCategory] = useState('ID_PROOF')
  const [file, setFile] = useState<File>()
  const upload = useMutation({
    mutationFn: () => {
      const data = new FormData()
      data.append('title', title)
      data.append('category', category)
      data.append('file', file!)
      return apiRaw(`/patients/${patientId}/documents`, { method: 'POST', body: data })
    },
    onSuccess: () => { setTitle(''); setFile(undefined); qc.invalidateQueries({ queryKey: ['documents', patientId] }) },
  })
  const open = async (id: string) => {
    const blob = await (await apiRaw(`/patients/${patientId}/documents/${id}/content`)).blob()
    const url = URL.createObjectURL(blob)
    window.open(url, '_blank', 'noopener')
    setTimeout(() => URL.revokeObjectURL(url), 60_000)
  }
  return (
    <Card title="Documents">
      <ErrorNote error={docs.error} />
      <Table head={['Title', 'Type', 'Size', '']} empty={docs.data?.length === 0}>
        {docs.data?.map((d) => (
          <tr key={d.id}>
            <td>{d.title}</td><td><Badge>{d.category}</Badge></td><td>{Math.ceil((d.sizeBytes ?? 0) / 1024)} KB</td>
            <td className="text-right"><Button variant="secondary" onClick={() => open(d.id!)}>Open</Button></td>
          </tr>
        ))}
      </Table>
      {can('document.write') && (
        <form className="mt-4 grid gap-3 sm:grid-cols-2" onSubmit={(e) => { e.preventDefault(); upload.mutate() }}>
          <Input required pattern=".*\S.*" placeholder="Title, e.g. Referral letter" value={title} onChange={(e) => setTitle(e.target.value)} />
          <Select value={category} onChange={(e) => setCategory(e.target.value)}>
            {['ID_PROOF', 'INSURANCE', 'REFERRAL', 'REPORT', 'CONSENT_FORM', 'OTHER'].map((c) => <option key={c} value={c}>{words(c)}</option>)}
          </Select>
          <input type="file" accept="application/pdf,image/jpeg,image/png" className="h-11" onChange={(e) => setFile(e.target.files?.[0])} />
          <Button type="submit" disabled={!file || upload.isPending}>Upload (PDF/JPEG/PNG, max 10 MB)</Button>
          <div className="sm:col-span-2"><ErrorNote error={upload.error} /></div>
        </form>
      )}
    </Card>
  )
}

/** Book a slot or issue a walk-in token for this patient. */
export function Booking({ patient }: P) {
  const doctors = useDoctors()
  const qc = useQueryClient()
  const [doctorId, setDoctorId] = useState('')
  const [date, setDate] = useState(todayISO())
  const [done, setDone] = useState<Schemas['AppointmentView']>()
  const slots = useQuery({
    queryKey: ['slots', doctorId, date],
    enabled: !!doctorId,
    queryFn: () => api<Schemas['Slot'][]>(`/doctors/${doctorId}/slots?date=${date}`),
  })
  const onBooked = (a: Schemas['AppointmentView']) => {
    setDone(a)
    qc.invalidateQueries({ queryKey: ['slots'] })
    qc.invalidateQueries({ queryKey: ['appointments'] })
  }
  const book = useMutation({
    mutationFn: (startAt: string) => api<Schemas['AppointmentView']>('/appointments', { method: 'POST', body: { patientId: patient.id, doctorId, startAt, type: 'NEW' } }),
    onSuccess: onBooked,
    onError: () => qc.invalidateQueries({ queryKey: ['slots'] }),
  })
  const walkIn = useMutation({
    mutationFn: () => api<Schemas['AppointmentView']>('/appointments/walk-in', { method: 'POST', body: { patientId: patient.id, doctorId, type: 'NEW' } }),
    onSuccess: (a) => { onBooked(a); printToken(a.tokenNumber!, a.doctorName, patient.mrn) },
  })

  return (
    <Card title="Appointment">
      <div className="grid gap-3 sm:grid-cols-2">
        <Field label="Doctor">
          <Select value={doctorId} onChange={(e) => { setDoctorId(e.target.value); setDone(undefined) }}>
            <option value="">Choose…</option>
            {doctors.data?.filter((d) => d.active).map((d) => <option key={d.id} value={d.id}>{d.fullName} · {d.specialization}</option>)}
          </Select>
        </Field>
        <Field label="Date"><Input type="date" min={todayISO()} value={date} onChange={(e) => setDate(e.target.value)} /></Field>
      </div>
      {done && (
        <p className="mt-4 rounded-lg bg-green-50 p-3 text-green-900 ring-1 ring-green-200">
          {done.source === 'WALK_IN' ? `Walk-in token ${done.tokenNumber} issued` : `Booked ${time(done.startAt)} on ${date}`} with {done.doctorName}.
        </p>
      )}
      <ErrorNote error={book.error ?? walkIn.error} />
      {doctorId && (
        <>
          <div className="mt-4 flex flex-wrap gap-2">
            {slots.data?.length === 0 && <p className="text-slate-500">No OPD slots left on this date.</p>}
            {slots.data?.map((s) => (
              <Button key={s.startAt} variant="secondary" disabled={!s.available || book.isPending}
                      onClick={() => book.mutate(s.startAt!)} className={s.available ? '' : 'line-through'}>
                {time(s.startAt)}
              </Button>
            ))}
          </div>
          {date === todayISO() && (
            <Button className="mt-4" onClick={() => walkIn.mutate()} disabled={walkIn.isPending}>Walk-in: issue token now</Button>
          )}
        </>
      )}
    </Card>
  )
}

/** Longitudinal record: every visit, newest first. */
export function Visits({ patientId }: { patientId: string }) {
  const visits = useQuery({ queryKey: ['visits', patientId], queryFn: () => api<Schemas['EncounterSummary'][]>(`/encounters?patientId=${patientId}`) })
  return (
    <Card title="Visits">
      <ErrorNote error={visits.error} />
      <Table head={['Date', 'Doctor', 'Complaint', 'Status']} empty={visits.data?.length === 0}>
        {visits.data?.map((v) => (
          <tr key={v.id}>
            <td><Link className="text-brand-700 hover:underline" to={`/encounters/${v.id}`}>{new Date(v.startedAt!).toLocaleDateString('en-IN', { timeZone: HOSPITAL_TZ })}</Link></td>
            <td>{v.doctorName}</td><td>{v.chiefComplaint ?? '—'}</td><td><Badge>{v.status}</Badge></td>
          </tr>
        ))}
      </Table>
    </Card>
  )
}
