import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { day, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'
import { LeaveForm, LeaveStatus, type LeaveBody } from './LeaveParts'

export default function LeaveDesk() {
  const facilityId = useFacilityId()
  const qc = useQueryClient()
  const requests = useQuery({
    queryKey: ['leave', facilityId], enabled: !!facilityId,
    queryFn: () => api<Schemas['LeaveView'][]>(`/hr/leave?facilityId=${facilityId}`),
  })
  const profiles = useQuery({
    queryKey: ['work-profiles', facilityId], enabled: !!facilityId,
    queryFn: () => api<Schemas['ProfileView'][]>(`/hr/profiles?facilityId=${facilityId}`),
  })
  const types = useQuery({ queryKey: ['leave-types'], queryFn: () => api<Schemas['LeaveTypeView'][]>('/hr/leave-types') })
  const [staffId, setStaffId] = useState('')
  const done = () => qc.invalidateQueries({ queryKey: ['leave'] })
  const enter = useMutation({ mutationFn: (body: LeaveBody) => api('/hr/leave', { method: 'POST', body: { ...body, staffId } }), onSuccess: done })
  const decide = useMutation({
    mutationFn: ({ id, approve }: { id: string; approve: boolean }) => api(`/hr/leave/${id}/decision`, { method: 'POST', body: { approve } }),
    onSuccess: done,
  })
  const cancel = useMutation({ mutationFn: (id: string) => api(`/hr/leave/${id}/cancel`, { method: 'POST' }), onSuccess: done })

  return (
    <>
      <PageTitle>Leave</PageTitle>
      <div className="space-y-6">
        <Card title="Requests">
          <ErrorNote error={requests.error ?? decide.error ?? cancel.error} />
          {requests.isLoading ? <Skeleton /> : (
            <Table head={['Staff', 'Dates', 'Type', 'Days', 'Status', '']} empty={requests.data?.length === 0}>
              {requests.data?.map((l) => (
                <tr key={l.id}>
                  <td className="font-medium">{l.staffName}</td>
                  <td>{day(l.from)}{l.to !== l.from && ` – ${day(l.to)}`}{l.reason && <div className="text-sm text-slate-500">{l.reason}</div>}</td>
                  <td>{l.typeName} {!l.paid && <Badge>Unpaid</Badge>}</td>
                  <td>{l.days}</td>
                  <td><LeaveStatus status={l.status} />{l.decidedBy && <div className="text-sm text-slate-500">{l.decidedBy}</div>}</td>
                  <td>
                    <div className="flex flex-wrap justify-end gap-2">
                      {l.status === 'PENDING' && <>
                        <Button onClick={() => decide.mutate({ id: l.id!, approve: true })}>Approve</Button>
                        <Button variant="secondary" onClick={() => decide.mutate({ id: l.id!, approve: false })}>Reject</Button>
                      </>}
                      {(l.status === 'PENDING' || l.status === 'APPROVED') &&
                        <Button variant="danger" onClick={() => confirm('Cancel this leave?') && cancel.mutate(l.id!)}>Cancel</Button>}
                    </div>
                  </td>
                </tr>
              ))}
            </Table>
          )}
        </Card>
        <Card title="Enter leave for someone">
          <LeaveForm types={types.data ?? []} submit={(body) => enter.mutate(body)} disabled={!staffId || enter.isPending}>
            <div className="sm:col-span-3">
              <Field label="Staff member">
                <Select value={staffId} onChange={(e) => setStaffId(e.target.value)}>
                  <option value="">Choose</option>
                  {profiles.data?.filter((p) => p.active).map((p) => <option key={p.staffId} value={p.staffId}>{p.fullName} ({p.employeeCode})</option>)}
                </Select>
              </Field>
            </div>
          </LeaveForm>
          <ErrorNote error={enter.error} />
        </Card>
        <Types types={types.data ?? []} />
      </div>
    </>
  )
}

/** Shared by every facility, so only hospital-wide HR can change them. */
function Types({ types }: { types: Schemas['LeaveTypeView'][] }) {
  const qc = useQueryClient()
  const [name, setName] = useState('')
  const [paid, setPaid] = useState(true)
  const [yearly, setYearly] = useState('')
  const [carry, setCarry] = useState('')
  const done = () => qc.invalidateQueries({ queryKey: ['leave-types'] })
  const add = useMutation({
    mutationFn: () => api('/hr/leave-types', { method: 'POST', body: { name, paid, yearlyDays: yearly ? Number(yearly) : null, carryForwardDays: yearly && carry ? Number(carry) : null, active: true } }),
    onSuccess: () => { setName(''); setYearly(''); setCarry(''); done() },
  })
  const toggle = useMutation({
    mutationFn: (t: Schemas['LeaveTypeView']) => api(`/hr/leave-types/${t.id}`, { method: 'PUT', body: { ...t, active: !t.active } }),
    onSuccess: done,
  })
  return (
    <Card title="Leave types">
      <form className="mb-4 grid items-end gap-3 sm:grid-cols-5" onSubmit={(e) => { e.preventDefault(); add.mutate() }}>
        <Field label="Type name"><Input required value={name} onChange={(e) => setName(e.target.value)} /></Field>
        <Field label="Days a year (blank: no limit)"><Input type="number" min={0.5} step={0.5} value={yearly} onChange={(e) => setYearly(e.target.value)} /></Field>
        <Field label="Carry forward up to (days)"><Input type="number" min={0.5} step={0.5} disabled={!yearly} value={carry} onChange={(e) => setCarry(e.target.value)} /></Field>
        <label className="flex h-11 items-center gap-2"><input type="checkbox" checked={paid} onChange={(e) => setPaid(e.target.checked)} /> Paid</label>
        <Button type="submit" disabled={add.isPending}>Add leave type</Button>
      </form>
      <ErrorNote error={add.error ?? toggle.error} />
      <Table head={['Name', 'Pay', 'Days a year', 'Carried forward', '']} empty={types.length === 0}>
        {types.map((t) => (
          <tr key={t.id}>
            <td>{t.name} {!t.active && <Badge>Not used</Badge>}</td>
            <td>{t.paid ? 'Paid' : 'Unpaid'}</td>
            <td>{t.yearlyDays ?? 'No limit'}</td>
            <td>{t.carryForwardDays ? `Up to ${t.carryForwardDays}` : 'None'}</td>
            <td className="text-right"><Button variant="secondary" onClick={() => toggle.mutate(t)}>{t.active ? 'Stop using' : 'Use again'}</Button></td>
          </tr>
        ))}
      </Table>
    </Card>
  )
}
