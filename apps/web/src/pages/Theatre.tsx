import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { surgeryStatus, surgeryTone, time, todayISO, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Skeleton, Table } from '../ui'

/** One day's operating list, and the theatres themselves. Book surgery from the patient's visit or stay. */
export default function Theatre() {
  const { can } = useAuth()
  const qc = useQueryClient()
  const facilityId = useFacilityId()
  const [date, setDate] = useState(todayISO())
  const list = useQuery({
    queryKey: ['surgeries', facilityId, date],
    enabled: !!facilityId,
    refetchInterval: 30_000,
    queryFn: () => api<Schemas['SurgerySummary'][]>(`/theatre/surgeries?facilityId=${facilityId}&date=${date}`),
  })
  const theatres = useQuery({ queryKey: ['theatres', facilityId], enabled: !!facilityId, queryFn: () => api<Schemas['TheatreView'][]>(`/theatre/theatres?facilityId=${facilityId}`) })
  const [form, setForm] = useState({ code: '', name: '' })
  const add = useMutation({
    mutationFn: () => api('/theatre/theatres', { method: 'POST', body: { ...form, facilityId } }),
    onSuccess: () => { setForm({ code: '', name: '' }); qc.invalidateQueries({ queryKey: ['theatres'] }) },
  })

  return (
    <>
      <PageTitle>Operation theatre</PageTitle>
      <div className="space-y-6">
        <Card title="Operating list" actions={<Field label="Date"><Input type="date" value={date} onChange={(e) => setDate(e.target.value)} /></Field>}>
          <ErrorNote error={list.error} />
          {list.isLoading ? <Skeleton /> : (
            <Table head={['Time', 'Theatre', 'Patient', 'Procedure', 'Surgeon', 'Status']} empty={list.data?.length === 0}>
              {list.data?.map((s) => (
                <tr key={s.id}>
                  <td>{time(s.startsAt)} – {time(s.endsAt)}</td>
                  <td>{s.theatreName}</td>
                  <td>{s.patient?.name} <span className="font-mono text-sm text-slate-500">{s.patient?.mrn}</span></td>
                  <td><Link className="font-medium text-brand-700 hover:underline" to={`/theatre/${s.id}`}>{s.procedureName}</Link>
                    {s.urgency === 'EMERGENCY' && <> <Badge tone="red">emergency</Badge></>}</td>
                  <td>{s.surgeonName}</td>
                  <td><Badge tone={surgeryTone(s.status)}>{surgeryStatus[s.status!]}</Badge></td>
                </tr>
              ))}
            </Table>
          )}
          <p className="mt-3 text-sm text-slate-600">Book surgery from the patient's visit or inpatient stay.</p>
        </Card>
        <Card title="Theatres">
          <ul className="mb-3 space-y-1">{theatres.data?.map((t) => <li key={t.id}><span className="font-mono text-sm">{t.code}</span> {t.name}</li>)}</ul>
          {theatres.data?.length === 0 && <p className="mb-3 text-slate-500">No theatre yet</p>}
          {can('ot.manage') && (
            <form className="grid gap-3 sm:grid-cols-[10rem_1fr_auto] sm:items-end" onSubmit={(e) => { e.preventDefault(); add.mutate() }}>
              <Field label="Theatre code"><Input value={form.code} onChange={(e) => setForm({ ...form, code: e.target.value.toUpperCase() })} /></Field>
              <Field label="Theatre name"><Input value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} /></Field>
              <Button type="submit" variant="secondary" disabled={!form.code || !form.name.trim()}>Add theatre</Button>
              <div className="sm:col-span-3"><ErrorNote error={add.error} /></div>
            </form>
          )}
        </Card>
      </div>
    </>
  )
}
