import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { dateTime, surgeryStatus, surgeryTone, useDoctors, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, Select } from '../ui'

const blank = { theatreId: '', surgeonId: '', anaesthetist: '', procedureName: '', urgency: 'ELECTIVE', start: '', minutes: '60', tariffId: '' }

/** Surgery for a visit or stay: what is booked, and booking more while it is open. */
export default function SurgeryCard({ encounterId, canBook }: { encounterId: string; canBook: boolean }) {
  const qc = useQueryClient()
  const facilityId = useFacilityId()
  const key = ['surgery-encounter', encounterId]
  const booked = useQuery({ queryKey: key, queryFn: () => api<Schemas['SurgerySummary'][]>(`/theatre/surgeries?encounterId=${encounterId}`) })
  const theatres = useQuery({ queryKey: ['theatres', facilityId], enabled: canBook && !!facilityId, queryFn: () => api<Schemas['TheatreView'][]>(`/theatre/theatres?facilityId=${facilityId}`) })
  const tariffs = useQuery({ queryKey: ['tariffs'], enabled: canBook, retry: false, queryFn: () => api<Schemas['TariffView'][]>('/tariffs') })
  const doctors = useDoctors()
  const [form, setForm] = useState(blank)
  const book = useMutation({
    mutationFn: () => api('/theatre/surgeries', { method: 'POST', body: {
      ...form, encounterId, start: new Date(form.start).toISOString(), minutes: Number(form.minutes), tariffId: form.tariffId || null } }),
    onSuccess: () => { setForm(blank); qc.invalidateQueries({ queryKey: key }) },
  })
  const f = (k: keyof typeof blank) => ({ value: form[k], onChange: (e: { target: { value: string } }) => setForm({ ...form, [k]: e.target.value }) })
  const ready = form.theatreId && form.surgeonId && form.anaesthetist.trim() && form.procedureName.trim() && form.start

  return (
    <Card title="Surgery">
      <ErrorNote error={booked.error} />
      {booked.data?.length === 0 && <p className="mb-3 text-slate-500">None booked</p>}
      <ul className="mb-3 space-y-2">
        {booked.data?.map((s) => (
          <li key={s.id} className="flex flex-wrap items-center gap-2">
            <Link className="font-medium text-brand-700 underline" to={`/theatre/${s.id}`}>{s.procedureName}</Link>
            <span className="text-sm text-slate-600">{dateTime(s.startsAt)}</span>
            <Badge tone={surgeryTone(s.status)}>{surgeryStatus[s.status!]}</Badge>
          </li>
        ))}
      </ul>
      {canBook && (
        <details>
          <summary className="min-h-11 cursor-pointer font-medium text-brand-700">Book surgery</summary>
          <form className="mt-2 grid gap-3 sm:grid-cols-2" onSubmit={(e) => { e.preventDefault(); book.mutate() }}>
            <Field label="Procedure"><Input {...f('procedureName')} /></Field>
            <Field label="Theatre"><Select {...f('theatreId')}><option value="">Choose…</option>{theatres.data?.map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</Select></Field>
            <Field label="Surgeon"><Select {...f('surgeonId')}><option value="">Choose…</option>{doctors.data?.filter((d) => d.facilityId === facilityId && d.active).map((d) => <option key={d.id} value={d.id}>{d.fullName}</option>)}</Select></Field>
            <Field label="Anaesthetist"><Input {...f('anaesthetist')} /></Field>
            <Field label="Starts"><Input type="datetime-local" {...f('start')} /></Field>
            <Field label="Minutes"><Input inputMode="numeric" {...f('minutes')} /></Field>
            <Field label="Urgency"><Select {...f('urgency')}><option value="ELECTIVE">Planned</option><option value="EMERGENCY">Emergency</option></Select></Field>
            {!!tariffs.data?.length && <Field label="Charge (optional)"><Select {...f('tariffId')}><option value="">Bill by hand</option>{tariffs.data.map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</Select></Field>}
            <div className="sm:col-span-2"><ErrorNote error={book.error} /></div>
            <Button type="submit" variant="secondary" disabled={!ready || book.isPending}>Book</Button>
          </form>
        </details>
      )}
    </Card>
  )
}
