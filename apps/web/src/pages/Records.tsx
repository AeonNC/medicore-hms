import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { dateTime, printSlip, useFacilityId, type SlipLine } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Table } from '../ui'

type Rec = Schemas['RecordView']
type Kind = 'BIRTH' | 'DEATH'
type Spec = { name: string; label: string; type?: string; options?: string[]; optional?: boolean }

const SEX = ['FEMALE', 'MALE', 'OTHER']
const FIELDS: Record<Kind, Spec[]> = {
  BIRTH: [
    { name: 'childName', label: 'Child name', optional: true }, { name: 'sex', label: 'Sex of child', options: SEX },
    { name: 'bornAt', label: 'Born at', type: 'datetime-local' }, { name: 'place', label: 'Place of birth' },
    { name: 'motherName', label: 'Mother name' }, { name: 'motherAgeYears', label: 'Mother age', type: 'number', optional: true },
    { name: 'fatherName', label: 'Father name', optional: true }, { name: 'address', label: 'Address' },
    { name: 'weightGrams', label: 'Weight in grams', type: 'number', optional: true },
    { name: 'deliveryType', label: 'Delivery', options: ['NORMAL', 'CAESAREAN', 'ASSISTED'] }, { name: 'attendedBy', label: 'Attended by' },
  ],
  DEATH: [
    { name: 'name', label: 'Name of the dead person' }, { name: 'sex', label: 'Sex', options: SEX },
    { name: 'ageYears', label: 'Age in years', type: 'number' }, { name: 'diedAt', label: 'Died at', type: 'datetime-local' },
    { name: 'place', label: 'Place of death' }, { name: 'causeImmediate', label: 'Immediate cause' },
    { name: 'causeUnderlying', label: 'Underlying cause', optional: true },
    { name: 'manner', label: 'Manner', options: ['NATURAL', 'ACCIDENT', 'SUICIDE', 'HOMICIDE', 'PENDING'] },
    { name: 'relativeName', label: 'Father or spouse name', optional: true }, { name: 'address', label: 'Address' },
    { name: 'certifiedBy', label: 'Certified by' },
  ],
}

const words = (v: string) => v.charAt(0) + v.slice(1).toLowerCase()
const detailsOf = (r: Rec) => (r.kind === 'BIRTH' ? r.birth : r.death) as Record<string, unknown> | undefined
const title = (r: Rec) => {
  if (r.withheld) return 'Restricted record'
  if (r.kind === 'DEATH') return r.death?.name
  return r.birth?.childName || `Child of ${r.birth?.motherName}`
}

function printRecord(r: Rec) {
  const bold = 'font-weight:700'
  const details = detailsOf(r) ?? {}
  const lines: SlipLine[] = [
    [`MediCore HMS · ${r.kind === 'BIRTH' ? 'Birth' : 'Death'} record`, `${bold};font-size:18px`],
    ['DRAFT CERTIFICATE. Not the statutory certificate.', `${bold};margin-bottom:12px`],
    [`Record number ${r.number}`, bold],
  ]
  if (r.correctsNumber) lines.push([`Replaces ${r.correctsNumber}`])
  for (const f of FIELDS[r.kind as Kind]) {
    const value = details[f.name]
    if (value !== undefined && value !== null && value !== '') lines.push([`${f.label}: ${f.type === 'datetime-local' ? String(value).replace('T', ' ') : value}`])
  }
  lines.push([`Entered by ${r.enteredBy}, verified by ${r.verifiedBy}, ${dateTime(r.registeredAt)}`, 'margin-top:12px'])
  printSlip(lines)
}

export default function Records() {
  const facilityId = useFacilityId()
  const { can } = useAuth()
  const qc = useQueryClient()
  const records = useQuery({
    queryKey: ['records', facilityId], enabled: !!facilityId,
    queryFn: () => api<Rec[]>(`/records?facilityId=${facilityId}`),
  })
  const [editing, setEditing] = useState<Rec>()
  const done = () => qc.invalidateQueries({ queryKey: ['records'] })
  const act = useMutation({
    mutationFn: ({ path, body }: { path: string; body?: unknown }) => api<Rec>(path, { method: 'POST', body }),
    onSuccess: done,
  })
  const withReason = (path: string, question: string, then?: (r: Rec) => void) => {
    const reason = prompt(question)
    if (reason) act.mutate({ path, body: { reason } }, { onSuccess: then })
  }

  return (
    <>
      <PageTitle>Birth and death records</PageTitle>
      <div className="space-y-6">
        {can('records.write') && <Entry key={editing?.id ?? 'new'} facilityId={facilityId} editing={editing} close={() => setEditing(undefined)} done={done} />}
        <Card title="Records">
          <ErrorNote error={records.error ?? act.error} />
          <Table head={['Number', 'Kind', 'Name', 'Status', '']} empty={records.data?.length === 0}>
            {records.data?.map((r) => (
              <tr key={r.id}>
                <td className="font-mono">{r.number ?? '—'}{r.correctsNumber && <div className="text-sm text-slate-500">replaces {r.correctsNumber}</div>}</td>
                <td>{words(r.kind!)}</td>
                <td>{title(r)}<div className="text-sm text-slate-500">entered by {r.enteredBy}</div></td>
                <td>
                  <Badge tone={r.status === 'REGISTERED' ? 'green' : r.status === 'DRAFT' ? 'amber' : 'slate'}>{words(r.status!)}</Badge>
                  {(r.correctionReason || r.cancelReason) && <div className="text-sm text-slate-500">{r.cancelReason ?? r.correctionReason}</div>}
                </td>
                <td>
                  <div className="flex flex-wrap justify-end gap-2">
                    {r.status === 'DRAFT' && !r.withheld && can('records.verify') &&
                      <Button onClick={() => confirm('Verified against the source? Registering gives a number and locks the record.') && act.mutate({ path: `/records/${r.id}/register` })}>Verify and register</Button>}
                    {r.status === 'DRAFT' && !r.withheld && can('records.write') && <>
                      <Button variant="secondary" onClick={() => setEditing(r)}>Change</Button>
                      <Button variant="danger" onClick={() => withReason(`/records/${r.id}/cancel`, 'Why is this draft cancelled?')}>Cancel draft</Button>
                    </>}
                    {r.status === 'REGISTERED' && !r.withheld && <>
                      <Button variant="secondary" onClick={() => printRecord(r)}>Print or save as PDF</Button>
                      {can('records.write') && <Button variant="secondary" onClick={() => withReason(`/records/${r.id}/corrections`, 'What is wrong with this record?', setEditing)}>Correct</Button>}
                    </>}
                  </div>
                </td>
              </tr>
            ))}
          </Table>
        </Card>
      </div>
    </>
  )
}

/** A new record, or a change to a draft. */
function Entry({ facilityId, editing, close, done }: { facilityId?: string; editing?: Rec; close: () => void; done: () => void }) {
  const [kind, setKind] = useState<Kind>((editing?.kind as Kind) ?? 'BIRTH')
  const [values, setValues] = useState<Record<string, string>>(() =>
    Object.fromEntries(Object.entries((editing && detailsOf(editing)) ?? {}).map(([k, v]) => [k, v == null ? '' : String(v)])))
  const [mrn, setMrn] = useState('')
  const value = (f: Spec) => values[f.name] ?? f.options?.[0] ?? ''
  const save = useMutation({
    mutationFn: async () => {
      let patientId: string | null = null
      if (mrn) {
        const [found] = await api<Schemas['PatientSummary'][]>('/patients/search', { method: 'POST', body: { query: mrn.trim() } })
        if (!found) throw new Error('No patient with that number')
        patientId = found.id!
      }
      const details = Object.fromEntries(FIELDS[kind].map((f) => [f.name, value(f) === '' ? null : f.type === 'number' ? Number(value(f)) : value(f)]))
      const body = { facilityId, kind, patientId, birth: kind === 'BIRTH' ? details : null, death: kind === 'DEATH' ? details : null }
      return api(editing ? `/records/${editing.id}` : '/records', { method: editing ? 'PUT' : 'POST', body })
    },
    onSuccess: () => { done(); setValues({}); setMrn(''); close() },
  })
  const incomplete = FIELDS[kind].some((f) => !f.optional && !value(f))
  return (
    <Card title={editing ? 'Change draft' : 'New record'}>
      <form className="grid gap-3 sm:grid-cols-3" onSubmit={(e) => { e.preventDefault(); save.mutate() }}>
        <Field label="Record of">
          <Select value={kind} disabled={!!editing} onChange={(e) => { setKind(e.target.value as Kind); setValues({}) }}>
            <option value="BIRTH">Birth</option><option value="DEATH">Death</option>
          </Select>
        </Field>
        <Field label={`${kind === 'BIRTH' ? 'Mother' : 'Patient'} MRN (optional)`}>
          <Input value={mrn} placeholder={editing?.patientId ? 'Already linked' : ''} onChange={(e) => setMrn(e.target.value.toUpperCase())} />
        </Field>
        <div />
        {FIELDS[kind].map((f) => (
          <Field key={f.name} label={f.optional ? `${f.label} (optional)` : f.label}>
            {f.options
              ? <Select value={value(f)} onChange={(e) => setValues({ ...values, [f.name]: e.target.value })}>{f.options.map((o) => <option key={o} value={o}>{words(o)}</option>)}</Select>
              : <Input type={f.type ?? 'text'} value={value(f)} onChange={(e) => setValues({ ...values, [f.name]: e.target.value })} />}
          </Field>
        ))}
        <div className="sm:col-span-3"><ErrorNote error={save.error} /></div>
        <div className="flex flex-wrap gap-2">
          <Button type="submit" disabled={incomplete || save.isPending}>Save draft</Button>
          {editing && <Button type="button" variant="secondary" onClick={close}>Stop changing</Button>}
        </div>
      </form>
    </Card>
  )
}
