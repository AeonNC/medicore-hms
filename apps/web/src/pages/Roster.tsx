import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { addDays, day, todayISO, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

const WEEKDAYS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun']

const monday = (iso: string) => addDays(iso, -((new Date(`${iso}T00:00:00Z`).getUTCDay() + 6) % 7))

export default function Roster() {
  const facilityId = useFacilityId()
  const { can } = useAuth()
  const qc = useQueryClient()
  const [from, setFrom] = useState(monday(todayISO()))
  const to = addDays(from, 6)
  const dates = WEEKDAYS.map((_, i) => addDays(from, i))

  const profiles = useQuery({
    queryKey: ['work-profiles', facilityId], enabled: !!facilityId,
    queryFn: () => api<Schemas['ProfileView'][]>(`/hr/profiles?facilityId=${facilityId}`),
  })
  const shifts = useQuery({
    queryKey: ['shifts', facilityId], enabled: !!facilityId,
    queryFn: () => api<Schemas['ShiftView'][]>(`/hr/shifts?facilityId=${facilityId}`),
  })
  const entries = useQuery({
    queryKey: ['roster', facilityId, from], enabled: !!facilityId,
    queryFn: () => api<Schemas['RosterEntryView'][]>(`/hr/roster?facilityId=${facilityId}&from=${from}&to=${to}`),
  })
  const departments = useQuery({
    queryKey: ['departments', facilityId], enabled: !!facilityId,
    queryFn: () => api<Schemas['DepartmentView'][]>(`/org/facilities/${facilityId}/departments`),
  })
  const [departmentId, setDepartmentId] = useState('')
  const done = () => qc.invalidateQueries({ queryKey: ['roster'] })
  const assign = useMutation({ mutationFn: (body: { staffId: string; shiftId: string; date: string }) => api('/hr/roster', { method: 'POST', body }), onSuccess: done })
  const remove = useMutation({ mutationFn: (id: string) => api(`/hr/roster/${id}`, { method: 'DELETE' }), onSuccess: done })
  const publish = useMutation({ mutationFn: () => api('/hr/roster/publish', { method: 'POST', body: { facilityId, from, to } }), onSuccess: done })

  const people = profiles.data?.filter((p) => p.active && (!departmentId || p.departmentId === departmentId)) ?? []
  const drafts = entries.data?.filter((e) => !e.published).length ?? 0

  return (
    <>
      <PageTitle>Roster</PageTitle>
      <div className="space-y-6">
        <Card title={`Week from ${day(from)}`} actions={
          <div className="flex flex-wrap gap-2">
            <Button variant="secondary" onClick={() => setFrom(addDays(from, -7))}>Previous week</Button>
            <Button variant="secondary" onClick={() => setFrom(addDays(from, 7))}>Next week</Button>
            <Button onClick={() => publish.mutate()} disabled={!drafts || publish.isPending}>Publish week{drafts ? ` (${drafts} draft)` : ''}</Button>
          </div>
        }>
          <div className="mb-4 max-w-xs">
            <Select aria-label="Department" value={departmentId} onChange={(e) => setDepartmentId(e.target.value)}>
              <option value="">All departments</option>
              {departments.data?.map((d) => <option key={d.id} value={d.id}>{d.name}</option>)}
            </Select>
          </div>
          <ErrorNote error={assign.error ?? remove.error ?? publish.error ?? entries.error} />
          {profiles.isLoading || entries.isLoading ? <Skeleton /> : (
            <Table head={['Staff', ...dates.map((d, i) => `${WEEKDAYS[i]} ${Number(d.slice(8))}`)]} empty={people.length === 0}>
              {people.map((p) => (
                <tr key={p.staffId}>
                  <td className="font-medium">{p.fullName}<div className="text-sm font-normal text-slate-500">{p.employeeCode}</div></td>
                  {dates.map((d) => (
                    <td key={d}>
                      <div className="space-y-1">
                        {entries.data?.filter((e) => e.staffId === p.staffId && e.date === d).map((e) => (
                          <button key={e.id} className="block min-h-11 rounded-lg px-2 text-left ring-1 ring-slate-300 hover:bg-red-50"
                                  aria-label={`Remove ${e.shiftName} for ${p.fullName} on ${d}`} onClick={() => remove.mutate(e.id!)}>
                            {e.shiftName} {!e.published && <Badge tone="amber">Draft</Badge>}
                          </button>
                        ))}
                        <Select aria-label={`Add shift for ${p.fullName} on ${d}`} value="" className="min-w-16"
                                onChange={(ev) => ev.target.value && assign.mutate({ staffId: p.staffId!, shiftId: ev.target.value, date: d })}>
                          <option value="">Add</option>
                          {shifts.data?.filter((s) => s.active).map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
                        </Select>
                      </div>
                    </td>
                  ))}
                </tr>
              ))}
            </Table>
          )}
          <p className="mt-3 text-sm text-slate-500">Select a shift on the roster to remove it. Staff see published shifts only.</p>
        </Card>
        <Shifts facilityId={facilityId} shifts={shifts.data ?? []} />
        <Holidays facilityId={facilityId} />
        {can('staff.manage') && <WorkDetails profiles={profiles.data ?? []} />}
      </div>
    </>
  )
}

function Shifts({ facilityId, shifts }: { facilityId?: string; shifts: Schemas['ShiftView'][] }) {
  const qc = useQueryClient()
  const [name, setName] = useState('')
  const [startTime, setStart] = useState('08:00')
  const [endTime, setEnd] = useState('16:00')
  const done = () => qc.invalidateQueries({ queryKey: ['shifts'] })
  const add = useMutation({
    mutationFn: () => api('/hr/shifts', { method: 'POST', body: { facilityId, name, startTime, endTime } }),
    onSuccess: () => { setName(''); done() },
  })
  const state = useMutation({ mutationFn: (s: Schemas['ShiftView']) => api(`/hr/shifts/${s.id}/active`, { method: 'PUT', body: { active: !s.active } }), onSuccess: done })
  return (
    <Card title="Shifts">
      <form className="mb-4 grid items-end gap-3 sm:grid-cols-4" onSubmit={(e) => { e.preventDefault(); add.mutate() }}>
        <Field label="Shift name"><Input value={name} onChange={(e) => setName(e.target.value)} /></Field>
        <Field label="Starts"><Input type="time" value={startTime} onChange={(e) => setStart(e.target.value)} /></Field>
        <Field label="Ends (earlier means next day)"><Input type="time" value={endTime} onChange={(e) => setEnd(e.target.value)} /></Field>
        <Button type="submit" disabled={!name || add.isPending}>Add shift</Button>
      </form>
      <ErrorNote error={add.error ?? state.error} />
      <Table head={['Name', 'Time', '']} empty={shifts.length === 0}>
        {shifts.map((s) => (
          <tr key={s.id}>
            <td>{s.name} {!s.active && <Badge>Not used</Badge>}</td>
            <td>{String(s.startTime).slice(0, 5)} – {String(s.endTime).slice(0, 5)}</td>
            <td className="text-right"><Button variant="secondary" onClick={() => state.mutate(s)}>{s.active ? 'Stop using' : 'Use again'}</Button></td>
          </tr>
        ))}
      </Table>
    </Card>
  )
}

function Holidays({ facilityId }: { facilityId?: string }) {
  const qc = useQueryClient()
  const holidays = useQuery({
    queryKey: ['holidays', facilityId], enabled: !!facilityId,
    queryFn: () => api<Schemas['HolidayView'][]>(`/hr/holidays?facilityId=${facilityId}`),
  })
  const [date, setDate] = useState(todayISO())
  const [name, setName] = useState('')
  const done = () => qc.invalidateQueries({ queryKey: ['holidays'] })
  const add = useMutation({ mutationFn: () => api('/hr/holidays', { method: 'POST', body: { facilityId, day: date, name } }), onSuccess: () => { setName(''); done() } })
  const remove = useMutation({ mutationFn: (id: string) => api(`/hr/holidays/${id}`, { method: 'DELETE' }), onSuccess: done })
  return (
    <Card title="Holidays">
      <form className="mb-4 grid items-end gap-3 sm:grid-cols-3" onSubmit={(e) => { e.preventDefault(); add.mutate() }}>
        <Field label="Date"><Input type="date" value={date} onChange={(e) => setDate(e.target.value)} /></Field>
        <Field label="Holiday name"><Input value={name} onChange={(e) => setName(e.target.value)} /></Field>
        <Button type="submit" disabled={!name || add.isPending}>Add holiday</Button>
      </form>
      <ErrorNote error={add.error ?? remove.error} />
      <Table head={['Date', 'Name', '']} empty={holidays.data?.length === 0}>
        {holidays.data?.map((h) => (
          <tr key={h.id}>
            <td>{day(h.day)}</td><td>{h.name}</td>
            <td className="text-right"><Button variant="secondary" onClick={() => remove.mutate(h.id!)}>Remove</Button></td>
          </tr>
        ))}
      </Table>
    </Card>
  )
}

/** Weekly off and employment dates: they decide which days count towards leave and pay. */
function WorkDetails({ profiles }: { profiles: Schemas['ProfileView'][] }) {
  const qc = useQueryClient()
  const [staffId, setStaffId] = useState('')
  const [form, setForm] = useState({ weeklyOff: [7] as number[], joinedOn: '', leftOn: '' })
  const choose = (id: string) => {
    const p = profiles.find((x) => x.staffId === id)
    setStaffId(id)
    setForm({ weeklyOff: p?.weeklyOff ?? [7], joinedOn: p?.joinedOn ?? '', leftOn: p?.leftOn ?? '' })
    save.reset()
  }
  const save = useMutation({
    mutationFn: () => api(`/hr/profiles/${staffId}`, { method: 'PUT', body: { weeklyOff: form.weeklyOff, joinedOn: form.joinedOn || null, leftOn: form.leftOn || null } }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['work-profiles'] }),
  })
  return (
    <Card title="Work details">
      <form className="grid items-end gap-3 sm:grid-cols-3" onSubmit={(e) => { e.preventDefault(); save.mutate() }}>
        <Field label="Staff member">
          <Select value={staffId} onChange={(e) => choose(e.target.value)}>
            <option value="">Choose</option>
            {profiles.map((p) => <option key={p.staffId} value={p.staffId}>{p.fullName} ({p.employeeCode})</option>)}
          </Select>
        </Field>
        <Field label="Joined on"><Input type="date" value={form.joinedOn} onChange={(e) => setForm({ ...form, joinedOn: e.target.value })} /></Field>
        <Field label="Left on"><Input type="date" value={form.leftOn} onChange={(e) => setForm({ ...form, leftOn: e.target.value })} /></Field>
        <fieldset className="flex flex-wrap gap-2 sm:col-span-3">
          <legend className="mb-1 text-sm font-medium text-slate-700">Weekly off</legend>
          {WEEKDAYS.map((d, i) => (
            <label key={d} className="flex h-11 items-center gap-2 rounded-lg px-3 ring-1 ring-slate-300 has-checked:bg-brand-50 has-checked:ring-brand-600">
              <input type="checkbox" checked={form.weeklyOff.includes(i + 1)}
                     onChange={(e) => setForm({ ...form, weeklyOff: e.target.checked ? [...form.weeklyOff, i + 1] : form.weeklyOff.filter((x) => x !== i + 1) })} /> {d}
            </label>
          ))}
        </fieldset>
        <Button type="submit" disabled={!staffId || save.isPending}>Save work details</Button>
        {save.isSuccess && <p role="status" className="self-center text-green-800">Saved.</p>}
        <div className="sm:col-span-3"><ErrorNote error={save.error} /></div>
      </form>
    </Card>
  )
}
