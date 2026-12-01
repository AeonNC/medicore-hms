import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { api, type Schemas } from '../api/client'
import { inr, todayISO, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Table } from '../ui'
import { monthName } from './Payslip'

export default function Payroll() {
  const facilityId = useFacilityId()
  const components = useQuery({ queryKey: ['pay-components'], queryFn: () => api<Schemas['PayComponentView'][]>('/payroll/components') })
  return (
    <>
      <PageTitle>Payroll</PageTitle>
      <div className="space-y-6">
        <Runs facilityId={facilityId} />
        <Salaries facilityId={facilityId} components={components.data ?? []} />
        <Components components={components.data ?? []} />
      </div>
    </>
  )
}

function Runs({ facilityId }: { facilityId?: string }) {
  const navigate = useNavigate()
  const lastMonth = () => {
    const d = new Date(`${todayISO().slice(0, 7)}-01T00:00:00Z`)
    d.setUTCMonth(d.getUTCMonth() - 1)
    return d.toISOString().slice(0, 7)
  }
  const [month, setMonth] = useState(lastMonth)
  const runs = useQuery({
    queryKey: ['pay-runs', facilityId], enabled: !!facilityId,
    queryFn: () => api<Schemas['PayRunSummary'][]>(`/payroll/runs?facilityId=${facilityId}`),
  })
  const create = useMutation({
    mutationFn: () => api<Schemas['PayRunView']>('/payroll/runs', { method: 'POST', body: { facilityId, month } }),
    onSuccess: (view) => navigate(`/payroll/${view.run!.id}`),
  })
  return (
    <Card title="Pay runs">
      <form className="mb-4 flex flex-wrap items-end gap-3" onSubmit={(e) => { e.preventDefault(); create.mutate() }}>
        <Field label="Month"><Input type="month" value={month} max={todayISO().slice(0, 7)} onChange={(e) => setMonth(e.target.value)} /></Field>
        <Button type="submit" disabled={!month || create.isPending}>Start pay run</Button>
      </form>
      <ErrorNote error={create.error ?? runs.error} />
      <Table head={['Month', 'Status', 'People', 'Net pay']} empty={runs.data?.length === 0}>
        {runs.data?.map((r) => (
          <tr key={r.id}>
            <td><Link className="inline-flex min-h-11 items-center font-medium text-brand-700 underline" to={`/payroll/${r.id}`}>{monthName(r.month)}</Link></td>
            <td><Badge tone={r.status === 'FINALISED' ? 'green' : 'amber'}>{r.status === 'FINALISED' ? 'Finalised' : 'Draft'}</Badge></td>
            <td>{r.people}</td>
            <td>{inr(r.net)}</td>
          </tr>
        ))}
      </Table>
    </Card>
  )
}

const summary = (s: Schemas['SalaryView']) =>
  [`Basic ${inr(s.basic)}`, ...(s.lines ?? []).map((l) => `${l.name} ${l.calc === 'PERCENT' ? `${l.value}%` : inr(l.value)}`)].join(' · ')

function Salaries({ facilityId, components }: { facilityId?: string; components: Schemas['PayComponentView'][] }) {
  const qc = useQueryClient()
  const staff = useQuery({ queryKey: ['staff'], queryFn: () => api<Schemas['StaffView'][]>('/staff') })
  const salaries = useQuery({
    queryKey: ['salaries', facilityId], enabled: !!facilityId,
    queryFn: () => api<Schemas['SalaryView'][]>(`/payroll/salaries?facilityId=${facilityId}`),
  })
  const people = staff.data?.filter((s) => s.facilityId === facilityId && s.active) ?? []
  const current: Record<string, Schemas['SalaryView'] | undefined> = Object.fromEntries(salaries.data?.map((s) => [s.staffId, s]) ?? [])
  const [staffId, setStaffId] = useState('')
  const [from, setFrom] = useState(todayISO().slice(0, 7))
  const [basic, setBasic] = useState('')
  const [values, setValues] = useState<Record<string, string>>({})
  const choose = (id: string) => {
    const s = current[id]
    setStaffId(id)
    setBasic(s?.basic != null ? String(s.basic) : '')
    setValues(Object.fromEntries(s?.lines?.map((l) => [l.componentId, String(l.value)]) ?? []))
    save.reset()
  }
  const usable = components.filter((c) => c.active)
  const save = useMutation({
    mutationFn: () => api(`/payroll/salaries/${staffId}`, {
      method: 'POST',
      body: {
        from: `${from}-01`,
        basic: Number(basic),
        lines: usable.filter((c) => values[c.id!]).map((c) => ({ componentId: c.id, value: Number(values[c.id!]) })),
      },
    }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['salaries'] }),
  })
  return (
    <Card title="Salaries">
      <form className="mb-4 grid items-end gap-3 sm:grid-cols-3" onSubmit={(e) => { e.preventDefault(); save.mutate() }}>
        <Field label="Staff member">
          <Select value={staffId} onChange={(e) => choose(e.target.value)}>
            <option value="">Choose</option>
            {people.map((s) => <option key={s.id} value={s.id}>{s.fullName} ({s.employeeCode})</option>)}
          </Select>
        </Field>
        <Field label="From month"><Input type="month" value={from} onChange={(e) => setFrom(e.target.value)} /></Field>
        <Field label="Basic pay a month"><Input type="number" min={0.01} step={0.01} value={basic} onChange={(e) => setBasic(e.target.value)} /></Field>
        {usable.map((c) => (
          <Field key={c.id} label={`${c.name} (${c.kind === 'EARNING' ? 'earning' : 'deduction'}, ${c.calc === 'PERCENT' ? '% of basic' : 'amount'})`}>
            <Input type="number" min={0.01} step={0.01} value={values[c.id!] ?? ''} onChange={(e) => setValues({ ...values, [c.id!]: e.target.value })} />
          </Field>
        ))}
        <Button type="submit" disabled={!staffId || !basic || !from || save.isPending}>Save salary</Button>
        {save.isSuccess && <p role="status" className="self-center text-green-800">Saved.</p>}
        <div className="sm:col-span-3"><ErrorNote error={save.error ?? salaries.error} /></div>
      </form>
      <Table head={['Staff', 'From', 'Monthly structure']} empty={people.length === 0}>
        {people.map((s) => (
          <tr key={s.id}>
            <td className="font-medium">{s.fullName}<div className="text-sm font-normal text-slate-500">{s.employeeCode}</div></td>
            <td>{current[s.id!] ? monthName(current[s.id!]!.from) : '—'}</td>
            <td>{current[s.id!] ? summary(current[s.id!]!) : <Badge tone="amber">Not set</Badge>}</td>
          </tr>
        ))}
      </Table>
    </Card>
  )
}

/** Shared by every facility, so only hospital-wide payroll staff can change them. */
function Components({ components }: { components: Schemas['PayComponentView'][] }) {
  const qc = useQueryClient()
  const [name, setName] = useState('')
  const [kind, setKind] = useState('EARNING')
  const [calc, setCalc] = useState('FIXED')
  const done = () => qc.invalidateQueries({ queryKey: ['pay-components'] })
  const add = useMutation({
    mutationFn: () => api('/payroll/components', { method: 'POST', body: { name, kind, calc } }),
    onSuccess: () => { setName(''); done() },
  })
  const toggle = useMutation({
    mutationFn: (c: Schemas['PayComponentView']) => api(`/payroll/components/${c.id}/active`, { method: 'PUT', body: { active: !c.active } }),
    onSuccess: done,
  })
  return (
    <Card title="Pay components">
      <p className="mb-3 text-sm text-slate-500">Basic pay is built in. PF, ESI, professional tax and income tax are not calculated.</p>
      <form className="mb-4 grid items-end gap-3 sm:grid-cols-4" onSubmit={(e) => { e.preventDefault(); add.mutate() }}>
        <Field label="Component name"><Input value={name} onChange={(e) => setName(e.target.value)} /></Field>
        <Field label="Adds or takes away">
          <Select value={kind} onChange={(e) => setKind(e.target.value)}><option value="EARNING">Earning</option><option value="DEDUCTION">Deduction</option></Select>
        </Field>
        <Field label="Worked out as">
          <Select value={calc} onChange={(e) => setCalc(e.target.value)}><option value="FIXED">Fixed amount</option><option value="PERCENT">Percentage of basic</option></Select>
        </Field>
        <Button type="submit" disabled={!name || add.isPending}>Add component</Button>
      </form>
      <ErrorNote error={add.error ?? toggle.error} />
      <Table head={['Name', 'Type', 'Worked out as', '']} empty={components.length === 0}>
        {components.map((c) => (
          <tr key={c.id}>
            <td>{c.name} {!c.active && <Badge>Not used</Badge>}</td>
            <td>{c.kind === 'EARNING' ? 'Earning' : 'Deduction'}</td>
            <td>{c.calc === 'PERCENT' ? 'Percentage of basic' : 'Fixed amount'}</td>
            <td className="text-right"><Button variant="secondary" onClick={() => toggle.mutate(c)}>{c.active ? 'Stop using' : 'Use again'}</Button></td>
          </tr>
        ))}
      </Table>
    </Card>
  )
}
