import { words } from '../words'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api, ApiError, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { bloodWords, dateTime, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

const COMPONENTS = ['PRBC', 'WHOLE_BLOOD', 'FFP', 'PLATELETS', 'CRYO']
const ABO = ['O', 'A', 'B', 'AB']

/** Requests, stock, screening queue and donors. Each section appears only for those who may use it. */
export default function BloodBank() {
  const { can } = useAuth()
  const facilityId = useFacilityId()
  return (
    <>
      <PageTitle>Blood bank</PageTitle>
      <div className="space-y-6">
        <Requests facilityId={facilityId} />
        <Stock facilityId={facilityId} />
        {can('bb.screen') && <Screening facilityId={facilityId} />}
        {can('bb.donor') && <Donors facilityId={facilityId} />}
      </div>
    </>
  )
}

function Requests({ facilityId }: { facilityId?: string }) {
  const requests = useQuery({
    queryKey: ['blood-requests', facilityId],
    enabled: !!facilityId,
    refetchInterval: 20_000,
    queryFn: () => api<Schemas['BloodRequestView'][]>(`/blood-bank/requests?facilityId=${facilityId}`),
  })
  return (
    <Card title="Requests">
      <ErrorNote error={requests.error} />
      {requests.isLoading ? <Skeleton /> : (
        <Table head={['Request', 'Patient', 'Needed', 'Reason', 'Status']} empty={requests.data?.length === 0}>
          {requests.data?.map((r) => (
            <tr key={r.id}>
              <td><Link className="font-medium text-brand-700 hover:underline" to={`/blood-bank/${r.id}`}>{r.requestNumber}</Link>
                {r.urgency === 'URGENT' && <> <Badge tone="red">urgent</Badge></>}</td>
              <td>{r.patient?.name} <span className="font-mono text-sm text-slate-500">{r.patient?.mrn}</span></td>
              <td>{r.quantity} × {bloodWords[r.component!]}</td>
              <td>{r.reason}</td>
              <td><Badge tone={r.status === 'FULFILLED' ? 'green' : r.status === 'CANCELLED' ? 'red' : 'amber'}>{r.status?.toLowerCase()}</Badge></td>
            </tr>
          ))}
        </Table>
      )}
      <p className="mt-3 text-sm text-slate-600">Doctors request blood from the patient's visit or inpatient stay.</p>
    </Card>
  )
}

function Stock({ facilityId }: { facilityId?: string }) {
  const { can } = useAuth()
  const qc = useQueryClient()
  const stock = useQuery({ queryKey: ['blood-units', facilityId], enabled: !!facilityId, queryFn: () => api<Schemas['BloodUnitView'][]>(`/blood-bank/units?facilityId=${facilityId}`) })
  const discard = useMutation({
    mutationFn: ({ id, reason }: { id: string; reason: string }) => api(`/blood-bank/units/${id}/discard`, { method: 'POST', body: { reason } }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['blood-units'] }),
  })
  return (
    <Card title="Stock">
      <ErrorNote error={stock.error ?? discard.error} />
      <Table head={['Unit', 'Component', 'Group', 'Expires', 'Status', '']} empty={stock.data?.length === 0}>
        {stock.data?.map((u) => (
          <tr key={u.id}>
            <td className="font-mono">{u.unitNumber}</td>
            <td>{bloodWords[u.component!]}</td>
            <td className="font-semibold">{u.group ?? 'not screened'}</td>
            <td>{dateTime(u.expiresAt)}{u.expired && <> <Badge tone="red">expired</Badge></>}</td>
            <td><Badge tone={u.status === 'AVAILABLE' && !u.expired ? 'green' : 'amber'}>{u.status?.toLowerCase()}</Badge></td>
            <td className="text-right">
              {can('bb.issue') && u.status !== 'ISSUED' && (
                <Button variant="danger" onClick={() => {
                  const reason = prompt(`Why is unit ${u.unitNumber} being discarded?`)?.trim()
                  if (reason) discard.mutate({ id: u.id!, reason })
                }}>Discard</Button>
              )}
            </td>
          </tr>
        ))}
      </Table>
    </Card>
  )
}

const TESTS = [['hivReactive', 'HIV'], ['hbsagReactive', 'Hepatitis B'], ['hcvReactive', 'Hepatitis C'], ['syphilisReactive', 'Syphilis'], ['malariaReactive', 'Malaria']] as const

function Screening({ facilityId }: { facilityId?: string }) {
  const waiting = useQuery({ queryKey: ['blood-screening', facilityId], enabled: !!facilityId, queryFn: () => api<Schemas['DonationView'][]>(`/blood-bank/donations?facilityId=${facilityId}`) })
  return (
    <Card title="Waiting for screening">
      <ErrorNote error={waiting.error} />
      {waiting.data?.length === 0 && <p className="text-slate-500">Nothing waiting</p>}
      <ul className="space-y-4">{waiting.data?.map((d) => <ScreeningForm key={d.id} donation={d} />)}</ul>
    </Card>
  )
}

function ScreeningForm({ donation }: { donation: Schemas['DonationView'] }) {
  const qc = useQueryClient()
  // No default: every test has to be answered by a person.
  const [results, setResults] = useState<Record<string, string>>({})
  const [abo, setAbo] = useState('')
  const [rh, setRh] = useState('')
  const save = useMutation({
    mutationFn: () => api(`/blood-bank/donations/${donation.id}/screening`, { method: 'POST', body: {
      ...Object.fromEntries(TESTS.map(([k]) => [k, results[k] === 'REACTIVE'])), abo, rh } }),
    onSuccess: () => ['blood-screening', 'blood-units', 'blood-donors'].forEach((k) => qc.invalidateQueries({ queryKey: [k] })),
  })
  const complete = abo && rh && TESTS.every(([k]) => results[k])
  return (
    <li className="rounded-lg p-3 ring-1 ring-slate-200">
      <p className="mb-2"><span className="font-mono">{donation.donationNumber}</span> · {donation.donorName} · {donation.units?.map((u) => bloodWords[u.component!]).join(', ')}</p>
      <form className="grid gap-3 sm:grid-cols-4" onSubmit={(e) => { e.preventDefault(); if (confirm('Save these results? They cannot be changed.')) save.mutate() }}>
        {TESTS.map(([k, label]) => (
          <Field key={k} label={`${label} for ${donation.donationNumber}`}>
            <Select value={results[k] ?? ''} onChange={(e) => setResults({ ...results, [k]: e.target.value })}>
              <option value="">Choose…</option><option value="NON_REACTIVE">Non-reactive</option><option value="REACTIVE">Reactive</option>
            </Select>
          </Field>
        ))}
        <Field label={`Group of ${donation.donationNumber}`}><Select value={abo} onChange={(e) => setAbo(e.target.value)}><option value="">Choose…</option>{ABO.map((a) => <option key={a} value={a}>{words(a)}</option>)}</Select></Field>
        <Field label={`Rh of ${donation.donationNumber}`}><Select value={rh} onChange={(e) => setRh(e.target.value)}><option value="">Choose…</option><option value="POSITIVE">Positive</option><option value="NEGATIVE">Negative</option></Select></Field>
        <div className="sm:col-span-4"><ErrorNote error={save.error} /></div>
        <Button type="submit" variant="secondary" disabled={!complete || save.isPending}>Save screening</Button>
      </form>
    </li>
  )
}

const blank = { name: '', sex: 'MALE', dateOfBirth: '', phone: '' }

function Donors({ facilityId }: { facilityId?: string }) {
  const qc = useQueryClient()
  const donors = useQuery({ queryKey: ['blood-donors', facilityId], enabled: !!facilityId, queryFn: () => api<Schemas['DonorView'][]>(`/blood-bank/donors?facilityId=${facilityId}`) })
  const [form, setForm] = useState(blank)
  const [component, setComponent] = useState('PRBC')
  const register = useMutation({
    mutationFn: async () => {
      const body = { ...form, phone: form.phone || null, facilityId }
      try {
        return await api('/blood-bank/donors', { method: 'POST', body })
      } catch (e) {
        if (!(e instanceof ApiError && e.code === 'POSSIBLE_DUPLICATE_DONOR')) throw e
        if (!confirm('A donor with this name and birth date is already registered. Is this a different person?')) throw e
        return api('/blood-bank/donors', { method: 'POST', body: { ...body, confirmNotDuplicate: true } })
      }
    },
    onSuccess: () => { setForm(blank); qc.invalidateQueries({ queryKey: ['blood-donors'] }) },
  })
  const donate = useMutation({
    mutationFn: (id: string) => api(`/blood-bank/donors/${id}/donations`, { method: 'POST', body: { volumeMl: 450, components: [component] } }),
    onSuccess: () => ['blood-donors', 'blood-screening', 'blood-units'].forEach((k) => qc.invalidateQueries({ queryKey: [k] })),
  })
  const f = (k: keyof typeof blank) => ({ value: form[k], onChange: (e: { target: { value: string } }) => setForm({ ...form, [k]: e.target.value }) })

  return (
    <Card title="Donors">
      <form className="mb-4 grid gap-3 sm:grid-cols-4" onSubmit={(e) => { e.preventDefault(); register.mutate() }}>
        <Field label="Donor name"><Input required pattern=".*\S.*" {...f('name')} /></Field>
        <Field label="Donor sex"><Select {...f('sex')}><option>MALE</option><option>FEMALE</option><option>OTHER</option></Select></Field>
        <Field label="Donor date of birth"><Input required type="date" {...f('dateOfBirth')} /></Field>
        <Field label="Donor mobile"><Input inputMode="numeric" maxLength={10} {...f('phone')} /></Field>
        <div className="sm:col-span-4"><ErrorNote error={register.error} /></div>
        <Button type="submit" variant="secondary" disabled={register.isPending}>Register donor</Button>
      </form>
      <Field label="Collect as">
        <Select className="max-w-60" value={component} onChange={(e) => setComponent(e.target.value)}>{COMPONENTS.map((c) => <option key={c} value={c}>{bloodWords[c]}</option>)}</Select>
      </Field>
      <ErrorNote error={donors.error ?? donate.error} />
      <Table head={['Donor', 'Name', 'Group', 'Last donation', '']} empty={donors.data?.length === 0}>
        {donors.data?.map((d) => (
          <tr key={d.id}>
            <td className="font-mono">{d.donorNumber}</td><td>{d.name}</td><td>{d.group ?? '—'}</td><td>{d.lastDonatedAt ? dateTime(d.lastDonatedAt) : '—'}</td>
            <td className="text-right">
              {d.deferred ? <Badge tone="red">deferred</Badge> : (
                <Button variant="secondary" onClick={() => confirm(`Record a 450 ml donation from ${d.name}?`) && donate.mutate(d.id!)}>Record donation</Button>
              )}
            </td>
          </tr>
        ))}
      </Table>
    </Card>
  )
}
