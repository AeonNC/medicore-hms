import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { printToken, time, todayISO, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Skeleton, Table } from '../ui'

const tone = { BOOKED: 'slate', CHECKED_IN: 'amber', IN_CONSULTATION: 'amber', COMPLETED: 'green', CANCELLED: 'red', NO_SHOW: 'red' } as const

export default function Appointments() {
  const { can } = useAuth()
  const facilityId = useFacilityId()
  const qc = useQueryClient()
  const [date, setDate] = useState(todayISO())
  const key = ['appointments', facilityId, date]
  const list = useQuery({
    queryKey: key,
    enabled: !!facilityId,
    refetchInterval: 30_000,
    queryFn: () => api<Schemas['AppointmentView'][]>(`/appointments?facilityId=${facilityId}&date=${date}`),
  })
  const act = useMutation({
    mutationFn: ({ id, action, body }: { id: string; action: string; body?: unknown }) =>
      api<Schemas['AppointmentView']>(`/appointments/${id}/${action}`, { method: 'POST', body }),
    onSuccess: (a, v) => {
      if (v.action === 'check-in') printToken(a.tokenNumber!, a.doctorName, a.patient?.mrn)
      qc.invalidateQueries({ queryKey: key })
    },
  })
  const cancel = (id: string) => {
    const reason = prompt('Reason for cancelling?')
    if (reason?.trim()) act.mutate({ id, action: 'cancel', body: { reason } })
  }
  const manage = can('appointment.manage')

  return (
    <>
      <PageTitle>Appointments</PageTitle>
      <Card actions={<Field label="Date"><Input type="date" value={date} onChange={(e) => setDate(e.target.value)} /></Field>}>
        <ErrorNote error={list.error ?? act.error} />
        {list.isLoading ? <Skeleton /> : (
          <Table head={['Time', 'Token', 'Patient', 'Doctor', 'Status', '']} empty={list.data?.length === 0}>
            {list.data?.map((a) => (
              <tr key={a.id}>
                <td>{time(a.startAt)}{a.source === 'WALK_IN' && <div className="text-sm text-slate-500">walk-in</div>}</td>
                <td className="text-xl font-semibold">{a.tokenNumber ?? '—'}</td>
                <td>
                  <Link className="font-medium text-brand-700 hover:underline" to={`/patients/${a.patient?.id}`}>{a.patient?.name}</Link>
                  <div className="font-mono text-sm text-slate-500">{a.patient?.mrn}</div>
                </td>
                <td>{a.doctorName}</td>
                <td><Badge tone={tone[a.status!]}>{a.status?.replace('_', ' ')}</Badge></td>
                <td className="space-x-2 text-right whitespace-nowrap">
                  {manage && a.status === 'BOOKED' && date === todayISO() &&
                    <Button onClick={() => act.mutate({ id: a.id!, action: 'check-in' })}>Check in</Button>}
                  {manage && a.status === 'BOOKED' && new Date(a.startAt!) < new Date() &&
                    <Button variant="secondary" onClick={() => act.mutate({ id: a.id!, action: 'no-show' })}>No-show</Button>}
                  {manage && (a.status === 'BOOKED' || a.status === 'CHECKED_IN') &&
                    <Button variant="danger" onClick={() => cancel(a.id!)}>Cancel</Button>}
                </td>
              </tr>
            ))}
          </Table>
        )}
      </Card>
    </>
  )
}
