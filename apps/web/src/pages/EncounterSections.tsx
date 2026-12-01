import { words } from '../words'
import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { api, ApiError, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { HOSPITAL_TZ, printSlip, useFacilityId } from '../shared'
import { Badge, Button, Card, Field, Input, Select, Table } from '../ui'

type E = Schemas['EncounterView']
export type Act = (v: { path: string; method?: string; body?: unknown }) => Promise<unknown>
type Props = { e: E; canWrite: boolean; act: Act }

const SOAP = [['history', 'History'], ['examination', 'Examination'], ['assessment', 'Assessment'], ['plan', 'Plan']] as const

export function Notes({ e, canWrite, act }: Props) {
  const { me } = useAuth()
  const draft = e.notes?.find((n) => n.status === 'DRAFT' && n.authorId === me?.id)
  const [text, setText] = useState<Record<string, string>>({})
  const value = (k: string) => text[k] ?? (draft as Record<string, string | undefined> | undefined)?.[k] ?? ''
  const body = () => ({ noteId: draft?.id ?? null, ...Object.fromEntries(SOAP.map(([k]) => [k, value(k) || null])) })
  const canStart = canWrite && (e.status === 'OPEN' || !!draft)

  return (
    <Card title="Consultation notes">
      <div className="space-y-4">
        {e.notes?.filter((n) => n.status !== 'DRAFT').map((n) => (
          <div key={n.id} className={`rounded-lg p-3 ring-1 ${n.status === 'AMENDED' ? 'bg-slate-50 text-slate-500 ring-slate-200' : 'ring-slate-300'}`}>
            <div className="mb-1 flex items-center gap-2 text-sm">
              <Badge tone={n.status === 'SIGNED' ? 'green' : 'slate'}>{n.status === 'AMENDED' ? 'Superseded' : n.amendsId ? 'Amendment' : 'Signed'}</Badge>
              <span>{n.authorName} · {n.signedAt && new Date(n.signedAt).toLocaleString('en-IN', { timeZone: HOSPITAL_TZ })}</span>
              {canWrite && n.status === 'SIGNED' && !draft && (
                <Button variant="secondary" className="ml-auto" onClick={() => act({ path: `/notes/${n.id}/amend` })}>Amend</Button>
              )}
            </div>
            {SOAP.map(([k, label]) => (n as Record<string, unknown>)[k] ? <p key={k}><b>{label}:</b> {String((n as Record<string, unknown>)[k])}</p> : null)}
          </div>
        ))}
        {canStart && (
          <form className="space-y-3" onSubmit={(ev) => { ev.preventDefault(); act({ path: '/note', method: 'PUT', body: body() }) }}>
            {draft?.amendsId && <Badge tone="amber">Amending a signed note</Badge>}
            {SOAP.map(([k, label]) => (
              <Field key={k} label={label}>
                <textarea rows={2} className="w-full rounded-lg border border-slate-300 p-3" value={value(k)}
                          onChange={(ev) => setText({ ...text, [k]: ev.target.value })} />
              </Field>
            ))}
            <div className="flex gap-3">
              <Button type="submit" variant="secondary">Save draft</Button>
              {draft && <Button type="button" onClick={async () => {
                await act({ path: '/note', method: 'PUT', body: body() })
                if (confirm('Sign this note? Signed notes can only be changed by an amendment.')) act({ path: `/notes/${draft.id}/sign` })
                setText({})
              }}>Sign</Button>}
            </div>
          </form>
        )}
      </div>
    </Card>
  )
}

export function Diagnoses({ e, canWrite, act }: Props) {
  const [q, setQ] = useState('')
  const [kind, setKind] = useState('PROVISIONAL')
  const codes = useQuery({
    queryKey: ['icd10', q],
    enabled: q.trim().length >= 2,
    queryFn: () => api<Schemas['CodeView'][]>(`/icd10?q=${encodeURIComponent(q.trim())}`),
  })
  const add = (code: string) => {
    act({ path: '/diagnoses', body: { code, kind, primary: !e.diagnoses?.some((d) => d.primary) } })
    setQ('')
  }
  return (
    <Card title="Diagnoses (ICD-10)">
      <Table head={['Code', 'Diagnosis', 'Type', '']} empty={!e.diagnoses?.length}>
        {e.diagnoses?.map((d) => (
          <tr key={d.id} className={d.status === 'ENTERED_IN_ERROR' ? 'text-slate-500 line-through' : ''}>
            <td className="font-mono">{d.code}</td>
            <td>{d.title} {d.primary && <Badge tone="green">primary</Badge>}</td>
            <td>{d.kind?.toLowerCase()}</td>
            <td className="text-right">{canWrite && d.status === 'ACTIVE' && (
              <Button variant="secondary" onClick={() => confirm(`Mark ${d.code} as entered in error? It stays visible, struck through.`) && act({ path: `/diagnoses/${d.id}/entered-in-error` })}>
                Entered in error
              </Button>
            )}</td>
          </tr>
        ))}
      </Table>
      {canWrite && e.status === 'OPEN' && (
        <div className="mt-4 space-y-2">
          <div className="grid gap-3 sm:grid-cols-[1fr_10rem]">
            <Input placeholder="Search ICD-10 code or term, e.g. fever or J06" value={q} onChange={(ev) => setQ(ev.target.value)} aria-label="Search ICD-10" />
            <Select value={kind} onChange={(ev) => setKind(ev.target.value)} aria-label="Diagnosis type"><option>PROVISIONAL</option><option>FINAL</option></Select>
          </div>
          <ul className="divide-y divide-slate-100">
            {codes.data?.map((c) => (
              <li key={c.code}><button type="button" className="w-full px-2 py-2 text-left hover:bg-slate-50" onClick={() => add(c.code!)}>
                <span className="font-mono">{c.code}</span> {c.title} {c.demo && <span className="text-sm text-slate-500">(demo subset)</span>}
              </button></li>
            ))}
          </ul>
        </div>
      )}
    </Card>
  )
}

const blankLine = { drugName: '', strength: '', form: 'TABLET', route: 'ORAL', dose: '1 tab', frequency: 'BD', durationDays: 5, instructions: '' }
const FORMS = ['TABLET', 'CAPSULE', 'SYRUP', 'INJECTION', 'DROPS', 'OINTMENT', 'INHALER', 'OTHER']
const ROUTES = ['ORAL', 'IV', 'IM', 'SC', 'TOPICAL', 'INHALED', 'EYE', 'EAR', 'NASAL', 'OTHER']
const FREQ = ['OD', 'BD', 'TDS', 'QID', 'HS', 'SOS', 'STAT', 'WEEKLY']

export function Prescriptions({ e, canWrite, act, patientName }: { e: E; canWrite: boolean; act: (v: { path: string; body?: unknown }) => Promise<E>; patientName: string }) {
  const [lines, setLines] = useState([{ ...blankLine }])
  const [notes, setNotes] = useState('')
  const [clash, setClash] = useState<string>()
  const [override, setOverride] = useState('')
  const set = (i: number, k: string, v: string | number) => setLines(lines.map((l, n) => (n === i ? { ...l, [k]: v } : l)))

  const submit = async () => {
    try {
      await act({ path: '/prescriptions', body: { items: lines.filter((l) => l.drugName.trim()), notes: notes || null, allergyOverride: override || null } })
      setLines([{ ...blankLine }]); setNotes(''); setClash(undefined); setOverride('')
    } catch (err) {
      if (err instanceof ApiError && err.code === 'ALLERGY_CONFLICT') setClash(err.message)
    }
  }
  return (
    <Card title="Prescriptions">
      <div className="space-y-3">
        {e.prescriptions?.map((p) => (
          <div key={p.id} className="rounded-lg p-3 ring-1 ring-slate-300">
            <div className="mb-2 flex items-center gap-2 text-sm">
              <Badge tone={p.status === 'ACTIVE' ? 'green' : 'red'}>{p.status}</Badge><span>{p.prescriberName}</span>
              {p.allergyOverride && <Badge tone="amber">allergy override</Badge>}
              <Button variant="secondary" className="ml-auto" onClick={() => printRx(e, p, patientName)}>Print</Button>
              {canWrite && p.status === 'ACTIVE' && <Button variant="danger" onClick={() => {
                const reason = prompt('Reason for cancelling this prescription?')
                if (reason?.trim()) act({ path: `/prescriptions/${p.id}/cancel`, body: { reason } })
              }}>Cancel</Button>}
            </div>
            <ol className="list-decimal pl-5 text-sm">
              {p.items?.map((i, n) => <li key={n}>{i.drugName} {i.strength} · {i.dose} {i.frequency} × {i.durationDays} d {i.instructions && `· ${i.instructions}`}</li>)}
            </ol>
          </div>
        ))}
        {canWrite && (
          <form className="space-y-3" onSubmit={(ev) => { ev.preventDefault(); submit() }}>
            {lines.map((l, i) => (
              <div key={i} className="grid grid-cols-2 gap-2 rounded-lg bg-slate-50 p-2 sm:grid-cols-4">
                <Input placeholder="Drug (generic name)" value={l.drugName} onChange={(ev) => set(i, 'drugName', ev.target.value)} aria-label={`Drug ${i + 1}`} />
                <Input placeholder="Strength, e.g. 500 mg" value={l.strength} onChange={(ev) => set(i, 'strength', ev.target.value)} />
                <Select value={l.form} onChange={(ev) => set(i, 'form', ev.target.value)}>{FORMS.map((f) => <option key={f} value={f}>{words(f)}</option>)}</Select>
                <Select value={l.route} onChange={(ev) => set(i, 'route', ev.target.value)}>{ROUTES.map((f) => <option key={f} value={f}>{words(f)}</option>)}</Select>
                <Input placeholder="Dose" value={l.dose} onChange={(ev) => set(i, 'dose', ev.target.value)} />
                <Select value={l.frequency} onChange={(ev) => set(i, 'frequency', ev.target.value)}>{FREQ.map((f) => <option key={f} value={f}>{words(f)}</option>)}</Select>
                <Input type="number" min={1} max={365} value={l.durationDays} onChange={(ev) => set(i, 'durationDays', Number(ev.target.value))} aria-label="Days" />
                <Input placeholder="Instructions, e.g. after food" value={l.instructions} onChange={(ev) => set(i, 'instructions', ev.target.value)} />
              </div>
            ))}
            <Button type="button" variant="secondary" onClick={() => setLines([...lines, { ...blankLine }])}>Add drug</Button>
            <Input placeholder="Notes for the pharmacist (optional)" value={notes} onChange={(ev) => setNotes(ev.target.value)} />
            {clash && (
              <div className="space-y-2 rounded-lg bg-red-50 p-3 ring-1 ring-red-200">
                <p className="font-medium text-red-800">{clash}</p>
                <Input placeholder="Clinical reason to prescribe anyway (min. 10 characters)" value={override} onChange={(ev) => setOverride(ev.target.value)} />
              </div>
            )}
            <Button type="submit" disabled={!lines.some((l) => l.drugName.trim()) || (!!clash && override.trim().length < 10)}>
              {clash ? 'Prescribe with override' : 'Issue prescription'}
            </Button>
          </form>
        )}
      </div>
    </Card>
  )
}

function printRx(e: E, p: Schemas['PrescriptionView'], patientName: string) {
  printSlip([
    ['MediCore HMS · Prescription', 'font-weight:700;font-size:16px'],
    [`${patientName} · ${e.patient?.mrn ?? ''}`], [`${e.doctorName ?? ''} · ${new Date().toLocaleDateString('en-IN', { timeZone: HOSPITAL_TZ })}`, 'margin-bottom:8px'],
    ...(p.items ?? []).map((i, n): [string, string] => [
      `${n + 1}. ${i.drugName} ${i.strength ?? ''} (${i.form?.toLowerCase()}) — ${i.dose} ${i.frequency} × ${i.durationDays} days${i.instructions ? ' · ' + i.instructions : ''}`, 'margin:4px 0']),
    ...(p.notes ? [[p.notes, 'margin-top:8px'] as [string, string]] : []),
    [`Signed: ${p.prescriberName}`, 'margin-top:16px'],
  ])
}

export function Referrals({ e, canWrite, act }: Props) {
  const facilityId = useFacilityId()
  const departments = useQuery({
    queryKey: ['departments', facilityId],
    enabled: !!facilityId,
    queryFn: () => api<Schemas['DepartmentView'][]>(`/org/facilities/${facilityId}/departments`),
  })
  const name = Object.fromEntries(departments.data?.map((d) => [d.id, d.name]) ?? [])
  const [form, setForm] = useState({ toDepartmentId: '', urgency: 'ROUTINE', reason: '' })
  return (
    <Card title="Referrals">
      <ul className="mb-3 space-y-1 text-sm">
        {e.referrals?.length === 0 && <li className="text-slate-500">None</li>}
        {e.referrals?.map((r) => <li key={r.id}><Badge tone={r.urgency === 'URGENT' ? 'red' : 'slate'}>{r.urgency}</Badge> {name[r.toDepartmentId!] ?? 'Department'}: {r.reason}</li>)}
      </ul>
      {canWrite && (
        <form className="grid gap-2 sm:grid-cols-2" onSubmit={(ev) => { ev.preventDefault(); act({ path: '/referrals', body: form }); setForm({ ...form, reason: '' }) }}>
          <Select required value={form.toDepartmentId} onChange={(ev) => setForm({ ...form, toDepartmentId: ev.target.value })} aria-label="Refer to department">
            <option value="">Refer to…</option>
            {departments.data?.filter((d) => d.type === 'CLINICAL' || d.type === 'DIAGNOSTIC').map((d) => <option key={d.id} value={d.id}>{d.name}</option>)}
          </Select>
          <Select value={form.urgency} onChange={(ev) => setForm({ ...form, urgency: ev.target.value })}><option>ROUTINE</option><option>URGENT</option></Select>
          <Input required pattern=".*\S.*" className="sm:col-span-2" placeholder="Reason" value={form.reason} onChange={(ev) => setForm({ ...form, reason: ev.target.value })} />
          <Button type="submit">Refer</Button>
        </form>
      )}
    </Card>
  )
}
