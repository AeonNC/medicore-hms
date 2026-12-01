import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { dateTime, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Table } from '../ui'

type Trip = Schemas['TripView']
type Vehicle = Schemas['VehicleView']

const TYPES: Record<string, string> = { BASIC: 'Basic life support', ADVANCED: 'Advanced life support', TRANSPORT: 'Patient transport' }
const STATUS: Record<string, string> = {
  REQUESTED: 'Waiting for a vehicle', ASSIGNED: 'Assigned', EN_ROUTE: 'En route', ARRIVED: 'Arrived', COMPLETED: 'Completed', CANCELLED: 'Cancelled',
}
const NEXT: Record<string, [string, string]> = { ASSIGNED: ['EN_ROUTE', 'Left'], EN_ROUTE: ['ARRIVED', 'Arrived'], ARRIVED: ['COMPLETED', 'Complete'] }
const blank = { callerName: '', callerPhone: '', pickup: '', destination: '', priority: 'EMERGENCY', note: '' }

export default function Ambulance() {
  const facilityId = useFacilityId()
  const qc = useQueryClient()
  const trips = useQuery({
    queryKey: ['trips', facilityId], enabled: !!facilityId, refetchInterval: 30_000,
    queryFn: () => api<Trip[]>(`/ambulance/trips?facilityId=${facilityId}`),
  })
  const vehicles = useQuery({
    queryKey: ['vehicles', facilityId], enabled: !!facilityId,
    queryFn: () => api<Vehicle[]>(`/ambulance/vehicles?facilityId=${facilityId}`),
  })
  const done = () => { qc.invalidateQueries({ queryKey: ['trips'] }); qc.invalidateQueries({ queryKey: ['vehicles'] }) }
  const act = useMutation({ mutationFn: ({ path, body }: { path: string; body: unknown }) => api(path, { method: 'POST', body }), onSettled: done })
  const [form, setForm] = useState(blank)
  const request = useMutation({
    mutationFn: () => api('/ambulance/trips', { method: 'POST', body: { ...form, facilityId } }),
    onSuccess: () => { setForm(blank); done() },
  })
  const free = vehicles.data?.filter((v) => v.active && !v.busy) ?? []

  return (
    <>
      <PageTitle>Ambulance</PageTitle>
      <div className="space-y-6">
        <Card title="New request">
          <form className="grid gap-3 sm:grid-cols-3" onSubmit={(e) => { e.preventDefault(); request.mutate() }}>
            <Field label="Caller name"><Input value={form.callerName} onChange={(e) => setForm({ ...form, callerName: e.target.value })} /></Field>
            <Field label="Caller phone"><Input type="tel" value={form.callerPhone} onChange={(e) => setForm({ ...form, callerPhone: e.target.value })} /></Field>
            <Field label="Priority">
              <Select value={form.priority} onChange={(e) => setForm({ ...form, priority: e.target.value })}>
                <option value="EMERGENCY">Emergency</option><option value="ROUTINE">Routine</option>
              </Select>
            </Field>
            <Field label="Pick up from"><Input value={form.pickup} onChange={(e) => setForm({ ...form, pickup: e.target.value })} /></Field>
            <Field label="Take to"><Input value={form.destination} onChange={(e) => setForm({ ...form, destination: e.target.value })} /></Field>
            <Field label="Note"><Input value={form.note} onChange={(e) => setForm({ ...form, note: e.target.value })} /></Field>
            <div className="sm:col-span-3"><ErrorNote error={request.error} /></div>
            <Button type="submit" disabled={!form.callerName || !form.callerPhone || !form.pickup || !form.destination || request.isPending}>Record request</Button>
          </form>
        </Card>
        <Card title="Trips">
          <ErrorNote error={trips.error ?? act.error} />
          <Table head={['Trip', 'Journey', 'Caller', 'Status', '']} empty={trips.data?.length === 0}>
            {trips.data?.map((t) => {
              const open = t.status !== 'COMPLETED' && t.status !== 'CANCELLED'
              const next = NEXT[t.status!]
              return (
                <tr key={t.id}>
                  <td className="font-mono">{t.number}<div className="text-sm text-slate-500">{dateTime(t.requestedAt)}</div>
                    {t.priority === 'EMERGENCY' && open && <Badge tone="red">Emergency</Badge>}</td>
                  <td>{t.pickup} → {t.destination}{t.note && <div className="text-sm text-slate-500">{t.note}</div>}</td>
                  <td>{t.callerName}<div className="text-sm text-slate-500">{t.callerPhone}</div></td>
                  <td>
                    <Badge tone={t.status === 'COMPLETED' ? 'green' : open ? 'amber' : 'slate'}>{STATUS[t.status!]}</Badge>
                    {t.registration && <div className="text-sm text-slate-500">{t.registration} · {t.driverName}</div>}
                    {t.cancelReason && <div className="text-sm text-slate-500">{t.cancelReason}</div>}
                  </td>
                  <td>
                    {open && (
                      <div className="flex flex-wrap justify-end gap-2">
                        {t.status === 'REQUESTED' && <Assign trip={t} vehicles={free} act={(body) => act.mutate({ path: `/ambulance/trips/${t.id}/assign`, body })} />}
                        {next && <Button onClick={() => act.mutate({ path: `/ambulance/trips/${t.id}/status`, body: { status: next[0] } })}>{next[1]}</Button>}
                        <Button variant="danger" onClick={() => {
                          const reason = prompt('Why is this trip cancelled?')
                          if (reason) act.mutate({ path: `/ambulance/trips/${t.id}/cancel`, body: { reason } })
                        }}>Cancel trip</Button>
                      </div>
                    )}
                  </td>
                </tr>
              )
            })}
          </Table>
        </Card>
        <Vehicles facilityId={facilityId} vehicles={vehicles.data ?? []} done={done} />
      </div>
    </>
  )
}

function Assign({ trip, vehicles, act }: { trip: Trip; vehicles: Vehicle[]; act: (body: unknown) => void }) {
  const [vehicleId, setVehicleId] = useState('')
  const [driverName, setDriverName] = useState('')
  return (
    <form className="flex flex-wrap gap-2" onSubmit={(e) => { e.preventDefault(); act({ vehicleId, driverName }) }}>
      <Select aria-label={`Vehicle for ${trip.number}`} value={vehicleId} onChange={(e) => setVehicleId(e.target.value)}>
        <option value="">{vehicles.length ? 'Vehicle' : 'No free vehicle'}</option>
        {vehicles.map((v) => <option key={v.id} value={v.id}>{v.registration}</option>)}
      </Select>
      <Input aria-label={`Driver for ${trip.number}`} placeholder="Driver" value={driverName} onChange={(e) => setDriverName(e.target.value)} />
      <Button type="submit" disabled={!vehicleId || !driverName}>Assign</Button>
    </form>
  )
}

function Vehicles({ facilityId, vehicles, done }: { facilityId?: string; vehicles: Vehicle[]; done: () => void }) {
  const [registration, setRegistration] = useState('')
  const [type, setType] = useState('BASIC')
  const add = useMutation({
    mutationFn: () => api('/ambulance/vehicles', { method: 'POST', body: { facilityId, registration, type } }),
    onSuccess: () => { setRegistration(''); done() },
  })
  const toggle = useMutation({ mutationFn: (v: Vehicle) => api(`/ambulance/vehicles/${v.id}/active`, { method: 'PUT', body: { active: !v.active } }), onSuccess: done })
  return (
    <Card title="Vehicles">
      <form className="mb-4 grid items-end gap-3 sm:grid-cols-3" onSubmit={(e) => { e.preventDefault(); add.mutate() }}>
        <Field label="Registration number"><Input value={registration} onChange={(e) => setRegistration(e.target.value.toUpperCase())} /></Field>
        <Field label="Kind">
          <Select value={type} onChange={(e) => setType(e.target.value)}>{Object.entries(TYPES).map(([value, label]) => <option key={value} value={value}>{label}</option>)}</Select>
        </Field>
        <Button type="submit" disabled={!registration || add.isPending}>Add vehicle</Button>
      </form>
      <ErrorNote error={add.error ?? toggle.error} />
      <Table head={['Registration', 'Kind', 'Now', '']} empty={vehicles.length === 0}>
        {vehicles.map((v) => (
          <tr key={v.id}>
            <td className="font-mono">{v.registration}</td>
            <td>{TYPES[v.type!]}</td>
            <td><Badge tone={!v.active ? 'slate' : v.busy ? 'amber' : 'green'}>{!v.active ? 'Not in use' : v.busy ? 'On a trip' : 'Free'}</Badge></td>
            <td className="text-right"><Button variant="secondary" onClick={() => toggle.mutate(v)}>{v.active ? 'Take out of use' : 'Use again'}</Button></td>
          </tr>
        ))}
      </Table>
    </Card>
  )
}
