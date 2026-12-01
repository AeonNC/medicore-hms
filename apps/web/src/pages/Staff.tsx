import { words } from '../words'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

const TYPES = ['DOCTOR', 'NURSE', 'TECHNICIAN', 'PHARMACIST', 'ADMINISTRATIVE', 'SUPPORT']
const DAYS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun']
const blank = { employeeCode: '', fullName: '', staffType: 'DOCTOR', departmentId: '', specialization: '', registrationNumber: '' }

export default function Staff() {
  const { can } = useAuth()
  const facilityId = useFacilityId()
  const qc = useQueryClient()
  const staff = useQuery({ queryKey: ['staff'], queryFn: () => api<Schemas['StaffView'][]>('/staff') })
  const departments = useQuery({
    queryKey: ['departments', facilityId],
    enabled: !!facilityId,
    queryFn: () => api<Schemas['DepartmentView'][]>(`/org/facilities/${facilityId}/departments`),
  })
  const deptName = Object.fromEntries(departments.data?.map((d) => [d.id, d.name]) ?? [])
  const [form, setForm] = useState(blank)
  const [timetableFor, setTimetableFor] = useState<Schemas['StaffView']>()
  const create = useMutation({
    mutationFn: () => api('/staff', { method: 'POST', body: { ...form, facilityId, departmentId: form.departmentId || null, active: true } }),
    onSuccess: () => { setForm(blank); qc.invalidateQueries({ queryKey: ['staff'] }) },
  })

  return (
    <>
      <PageTitle>Staff</PageTitle>
      <div className="space-y-6">
        {can('staff.manage') && (
          <Card title="Add staff member">
            <form className="grid gap-3 sm:grid-cols-3" onSubmit={(e) => { e.preventDefault(); create.mutate() }}>
              <Input required placeholder="Employee code, e.g. EMP-1042" value={form.employeeCode} onChange={(e) => setForm({ ...form, employeeCode: e.target.value.toUpperCase() })} />
              <Input required placeholder="Full name" value={form.fullName} onChange={(e) => setForm({ ...form, fullName: e.target.value })} />
              <Select value={form.staffType} onChange={(e) => setForm({ ...form, staffType: e.target.value })}>{TYPES.map((t) => <option key={t} value={t}>{words(t)}</option>)}</Select>
              <Select value={form.departmentId} onChange={(e) => setForm({ ...form, departmentId: e.target.value })}>
                <option value="">No department</option>
                {departments.data?.map((d) => <option key={d.id} value={d.id}>{d.name}</option>)}
              </Select>
              <Input placeholder="Specialization" value={form.specialization} onChange={(e) => setForm({ ...form, specialization: e.target.value })} />
              <Input placeholder="Council registration no." value={form.registrationNumber} onChange={(e) => setForm({ ...form, registrationNumber: e.target.value })} />
              <div className="sm:col-span-3"><ErrorNote error={create.error} /></div>
              <Button type="submit" disabled={create.isPending}>Add</Button>
            </form>
          </Card>
        )}
        {timetableFor && <Timetable doctor={timetableFor} onClose={() => setTimetableFor(undefined)} />}
        <Card>
          <ErrorNote error={staff.error} />
          {staff.isLoading ? <Skeleton /> : (
            <Table head={['Code', 'Name', 'Type', 'Department', 'Status', '']} empty={staff.data?.length === 0}>
              {staff.data?.map((s) => (
                <tr key={s.id}>
                  <td className="font-mono">{s.employeeCode}</td>
                  <td>{s.fullName}<div className="text-sm text-slate-500">{s.specialization}</div></td>
                  <td><Badge>{s.staffType}</Badge></td>
                  <td>{deptName[s.departmentId!] ?? '—'}</td>
                  <td><Badge tone={s.active ? 'green' : 'red'}>{s.active ? 'Active' : 'Inactive'}</Badge></td>
                  <td className="text-right">{s.staffType === 'DOCTOR' && can('availability.manage') &&
                    <Button variant="secondary" onClick={() => setTimetableFor(s)}>OPD timetable</Button>}</td>
                </tr>
              ))}
            </Table>
          )}
        </Card>
      </div>
    </>
  )
}

/** One OPD session per selected day; the same hours and slot length across the week keeps this simple. */
function Timetable({ doctor, onClose }: { doctor: Schemas['StaffView']; onClose: () => void }) {
  const current = useQuery({
    queryKey: ['availability', doctor.id],
    queryFn: () => api<Schemas['AvailabilityInput'][]>(`/doctors/${doctor.id}/availability`),
  })
  const first = current.data?.[0]
  const [days, setDays] = useState<number[]>()
  const [start, setStart] = useState<string>()
  const [end, setEnd] = useState<string>()
  const [slot, setSlot] = useState<number>()
  const chosenDays = days ?? current.data?.map((a) => a.dayOfWeek!) ?? [1, 2, 3, 4, 5, 6]
  const s = start ?? first?.startTime?.slice(0, 5) ?? '09:00'
  const e = end ?? first?.endTime?.slice(0, 5) ?? '13:00'
  const m = slot ?? first?.slotMinutes ?? 15
  const save = useMutation({
    mutationFn: () => api(`/doctors/${doctor.id}/availability`, {
      method: 'PUT', body: chosenDays.map((d) => ({ dayOfWeek: d, startTime: s, endTime: e, slotMinutes: m })),
    }),
    onSuccess: onClose,
  })
  return (
    <Card title={`OPD timetable · ${doctor.fullName}`}>
      <div className="mb-4 flex flex-wrap gap-2">
        {DAYS.map((d, i) => (
          <label key={d} className="flex h-11 items-center gap-2 rounded-lg px-3 ring-1 ring-slate-300 has-checked:bg-brand-50 has-checked:ring-brand-600">
            <input type="checkbox" checked={chosenDays.includes(i + 1)}
                   onChange={(ev) => setDays(ev.target.checked ? [...chosenDays, i + 1] : chosenDays.filter((x) => x !== i + 1))} /> {d}
          </label>
        ))}
      </div>
      <div className="grid gap-3 sm:grid-cols-4">
        <Field label="From"><Input type="time" value={s} onChange={(ev) => setStart(ev.target.value)} /></Field>
        <Field label="To"><Input type="time" value={e} onChange={(ev) => setEnd(ev.target.value)} /></Field>
        <Field label="Minutes per patient"><Input type="number" min={5} max={120} value={m} onChange={(ev) => setSlot(Number(ev.target.value))} /></Field>
      </div>
      <ErrorNote error={save.error} />
      <div className="mt-4 flex gap-3">
        <Button onClick={() => save.mutate()} disabled={save.isPending}>Save timetable</Button>
        <Button variant="secondary" onClick={onClose}>Close</Button>
      </div>
    </Card>
  )
}
