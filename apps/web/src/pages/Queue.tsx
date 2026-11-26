import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { ageSex, useDoctors } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, PageTitle, Select, Table } from '../ui'

const tone = { WAITING: 'slate', CALLED: 'amber', SERVED: 'green', SKIPPED: 'red' } as const

/** Doctor's OPD queue for today. Refreshes every 10 seconds so several desks stay in step. */
export default function Queue() {
  const { can } = useAuth()
  const doctors = useDoctors()
  const qc = useQueryClient()
  const [doctorId, setDoctorId] = useState('')
  const key = ['queue', doctorId]
  const queue = useQuery({
    queryKey: key,
    enabled: !!doctorId,
    refetchInterval: 10_000,
    queryFn: () => api<Schemas['TokenView'][]>(`/doctors/${doctorId}/queue`),
  })
  const move = useMutation({
    mutationFn: ({ id, action }: { id: string; action: string }) => api(`/queue/${id}/${action}`, { method: 'POST' }),
    onSuccess: () => qc.invalidateQueries({ queryKey: key }),
  })
  const tokens = queue.data ?? []
  const current = tokens.find((t) => t.status === 'CALLED')
  const waiting = tokens.filter((t) => t.status === 'WAITING').length
  const manage = can('queue.manage')

  return (
    <>
      <PageTitle>OPD queue</PageTitle>
      <div className="space-y-6">
        <Field label="Doctor">
          <Select value={doctorId} onChange={(e) => setDoctorId(e.target.value)}>
            <option value="">Choose…</option>
            {doctors.data?.map((d) => <option key={d.id} value={d.id}>{d.fullName} · {d.specialization}</option>)}
          </Select>
        </Field>
        {doctorId && (
          <>
            <div className="grid gap-4 sm:grid-cols-2">
              <Card title="Now serving"><p className="text-6xl font-bold text-brand-700">{current?.tokenNumber ?? '—'}</p></Card>
              <Card title="Waiting"><p className="text-6xl font-bold">{waiting}</p></Card>
            </div>
            <Card>
              <ErrorNote error={queue.error ?? move.error} />
              <Table head={['Token', 'Patient', 'Status', '']} empty={tokens.length === 0}>
                {tokens.map((t) => (
                  <tr key={t.id}>
                    <td className="text-2xl font-semibold">{t.tokenNumber}</td>
                    <td>{t.patient?.name} <span className="text-slate-500">{t.patient && ageSex(t.patient)}</span></td>
                    <td><Badge tone={tone[t.status!]}>{t.status}</Badge></td>
                    <td className="space-x-2 text-right whitespace-nowrap">
                      {manage && (t.status === 'WAITING' || t.status === 'SKIPPED') &&
                        <Button onClick={() => move.mutate({ id: t.id!, action: 'call' })} disabled={!!current}>Call</Button>}
                      {manage && t.status === 'CALLED' && <>
                        <Button onClick={() => move.mutate({ id: t.id!, action: 'serve' })}>Done</Button>
                        <Button variant="secondary" onClick={() => move.mutate({ id: t.id!, action: 'requeue' })}>Back to queue</Button>
                      </>}
                      {manage && (t.status === 'WAITING' || t.status === 'CALLED') &&
                        <Button variant="danger" onClick={() => move.mutate({ id: t.id!, action: 'skip' })}>Skip</Button>}
                    </td>
                  </tr>
                ))}
              </Table>
            </Card>
          </>
        )}
      </div>
    </>
  )
}
