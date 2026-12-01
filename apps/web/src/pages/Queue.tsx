import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useCallback, useEffect, useState } from 'react'
import { api, apiRaw, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { ageSex, useDoctors } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, PageTitle, Select, Table } from '../ui'

const tone = { WAITING: 'slate', CALLED: 'amber', SERVED: 'green', SKIPPED: 'red' } as const

/**
 * Calls `changed` whenever the server says this doctor's queue moved. The server closes the stream every few minutes;
 * it is opened again, after a pause if it failed.
 */
function useQueuePush(doctorId: string, changed: () => void) {
  useEffect(() => {
    if (!doctorId) return
    const stop = new AbortController()
    const listen = async () => {
      while (!stop.signal.aborted) {
        try {
          const reader = (await apiRaw(`/doctors/${doctorId}/queue/stream`, { signal: stop.signal })).body!.getReader()
          const text = new TextDecoder()
          for (let part = await reader.read(); !part.done; part = await reader.read()) {
            if (text.decode(part.value).includes('changed')) changed()
          }
        } catch {
          if (stop.signal.aborted) return
        }
        await new Promise((resume) => setTimeout(resume, 3000))
      }
    }
    void listen()
    return () => stop.abort()
  }, [doctorId, changed])
}

/** Doctor's OPD queue for today. Updated as it changes, so several desks stay in step. */
export default function Queue() {
  const { can } = useAuth()
  const doctors = useDoctors()
  const qc = useQueryClient()
  const [doctorId, setDoctorId] = useState('')
  const key = ['queue', doctorId]
  const queue = useQuery({
    queryKey: key,
    enabled: !!doctorId,
    refetchInterval: 60_000, // in case a push is missed
    queryFn: () => api<Schemas['TokenView'][]>(`/doctors/${doctorId}/queue`),
  })
  const refresh = useCallback(() => { void qc.invalidateQueries({ queryKey: ['queue', doctorId] }) }, [qc, doctorId])
  useQueuePush(doctorId, refresh)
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
              <Card title="Now serving"><p className="text-4xl font-bold text-brand-700">{current?.tokenNumber ?? '—'}</p></Card>
              <Card title="Waiting"><p className="text-4xl font-bold">{waiting}</p></Card>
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
