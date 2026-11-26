import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useNavigate } from 'react-router'
import { api, type Schemas } from '../api/client'
import { ageSex, useDoctors } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, PageTitle, Select, Table } from '../ui'

const tone = { WAITING: 'slate', CALLED: 'amber', SERVED: 'green', SKIPPED: 'red' } as const

/** Doctor's home: today's queue for their own OPD; call the next patient and open the consultation. */
export default function Consult() {
  const navigate = useNavigate()
  const qc = useQueryClient()
  const me = useQuery({ queryKey: ['staff', 'me'], retry: false, queryFn: () => api<Schemas['StaffView']>('/staff/me') })
  const doctors = useDoctors()
  const [picked, setPicked] = useState('')
  const doctorId = me.data?.id ?? picked
  const queue = useQuery({
    queryKey: ['queue', doctorId],
    enabled: !!doctorId,
    refetchInterval: 10_000,
    queryFn: () => api<Schemas['TokenView'][]>(`/doctors/${doctorId}/queue`),
  })
  const open = useMutation({
    mutationFn: async (t: Schemas['TokenView']) => {
      if (t.status === 'WAITING' || t.status === 'SKIPPED') await api(`/queue/${t.id}/call`, { method: 'POST' })
      return api<Schemas['EncounterView']>(`/appointments/${t.appointmentId}/encounter`)
    },
    onSuccess: (e) => {
      qc.invalidateQueries({ queryKey: ['queue', doctorId] })
      navigate(`/encounters/${e.id}`)
    },
  })
  const tokens = queue.data ?? []
  const next = tokens.find((t) => t.status === 'CALLED') ?? tokens.find((t) => t.status === 'WAITING')

  return (
    <>
      <PageTitle>My consultations</PageTitle>
      <div className="space-y-6">
        {!me.data && !me.isLoading && (
          <Field label="Doctor (your account is not linked to a staff profile)">
            <Select value={picked} onChange={(e) => setPicked(e.target.value)}>
              <option value="">Choose…</option>
              {doctors.data?.map((d) => <option key={d.id} value={d.id}>{d.fullName}</option>)}
            </Select>
          </Field>
        )}
        {doctorId && (
          <>
            <Card title={me.data ? `${me.data.fullName} · today` : 'Today'}
                  actions={next && <Button onClick={() => open.mutate(next)} disabled={open.isPending}>
                    {next.status === 'CALLED' ? `Continue token ${next.tokenNumber}` : `Call next (token ${next.tokenNumber})`}
                  </Button>}>
              <p className="text-slate-600">
                Waiting: <b>{tokens.filter((t) => t.status === 'WAITING').length}</b> · Seen: <b>{tokens.filter((t) => t.status === 'SERVED').length}</b>
              </p>
            </Card>
            <Card>
              <ErrorNote error={queue.error ?? open.error} />
              <Table head={['Token', 'Patient', 'Status', '']} empty={tokens.length === 0}>
                {tokens.map((t) => (
                  <tr key={t.id}>
                    <td className="text-2xl font-semibold">{t.tokenNumber}</td>
                    <td>{t.patient?.name} <span className="text-slate-500">{t.patient && ageSex(t.patient)} · {t.patient?.mrn}</span></td>
                    <td><Badge tone={tone[t.status!]}>{t.status}</Badge></td>
                    <td className="text-right">
                      <Button variant="secondary" onClick={() => open.mutate(t)} disabled={open.isPending}>
                        {t.status === 'SERVED' ? 'View' : 'Open'}
                      </Button>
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
