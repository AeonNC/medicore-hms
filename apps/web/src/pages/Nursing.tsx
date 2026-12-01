import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { dateTime } from '../shared'
import { Button, Card, ErrorNote, Field, Input, Select } from '../ui'

type N = Schemas['NursingView']

/** Nursing notes and fluid intake/output for one stay. Nothing is edited; a wrong fluid entry is struck out. */
export default function Nursing({ admissionId, canWrite }: { admissionId: string; canWrite: boolean }) {
  const qc = useQueryClient()
  const key = ['nursing', admissionId]
  const base = `/inpatient/admissions/${admissionId}/nursing`
  const nursing = useQuery({ queryKey: key, queryFn: () => api<N>(base) })
  const write = useMutation({
    mutationFn: ({ path, body }: { path: string; body: unknown }) => api<N>(base + path, { method: 'POST', body }),
    onSuccess: (n) => qc.setQueryData(key, n),
  })
  const [note, setNote] = useState('')
  const [fluid, setFluid] = useState({ direction: 'IN', kind: '', volumeMl: '' })
  const strike = (id: string) => {
    const reason = prompt('What is wrong with this entry? It stays visible, struck through.')?.trim()
    if (reason) write.mutate({ path: `/fluids/${id}/error`, body: { reason } })
  }
  const n = nursing.data

  return (
    <div className="grid gap-6 lg:grid-cols-2">
      <Card title="Nursing notes">
        <ErrorNote error={nursing.error ?? write.error} />
        {canWrite && (
          <form className="mb-3 space-y-2" onSubmit={(e) => { e.preventDefault(); write.mutateAsync({ path: '/notes', body: { text: note } }).then(() => setNote('')).catch(() => undefined) }}>
            <textarea rows={2} aria-label="Nursing note" className="w-full rounded-lg border border-slate-300 p-3" value={note} onChange={(e) => setNote(e.target.value)} />
            <Button type="submit" variant="secondary" disabled={!note.trim()}>Add nursing note</Button>
          </form>
        )}
        {n?.notes?.length === 0 && <p className="text-slate-500">None written</p>}
        <ul className="space-y-2">
          {n?.notes?.map((x, i) => <li key={i}><p className="whitespace-pre-wrap">{x.text}</p><p className="text-sm text-slate-500">{x.by}, {dateTime(x.at)}</p></li>)}
        </ul>
      </Card>
      <Card title="Intake and output">
        <p className="mb-3">Today: <b>{n?.intakeToday ?? 0} ml</b> in · <b>{n?.outputToday ?? 0} ml</b> out</p>
        {canWrite && (
          <form className="mb-3 flex flex-wrap items-end gap-2" onSubmit={(e) => {
            e.preventDefault()
            write.mutateAsync({ path: '/fluids', body: { ...fluid, volumeMl: Number(fluid.volumeMl) } }).then(() => setFluid({ ...fluid, kind: '', volumeMl: '' })).catch(() => undefined)
          }}>
            <Field label="In or out"><Select value={fluid.direction} onChange={(e) => setFluid({ ...fluid, direction: e.target.value })}><option value="IN">In</option><option value="OUT">Out</option></Select></Field>
            <Field label="What (oral, IV, urine)"><Input required pattern=".*\S.*" value={fluid.kind} onChange={(e) => setFluid({ ...fluid, kind: e.target.value })} /></Field>
            <Field label="Volume ml"><Input inputMode="numeric" value={fluid.volumeMl} onChange={(e) => setFluid({ ...fluid, volumeMl: e.target.value })} /></Field>
            <Button type="submit" variant="secondary" disabled={!Number(fluid.volumeMl)}>Record fluid</Button>
          </form>
        )}
        <ul className="space-y-1 text-sm">
          {n?.fluids?.map((f) => (
            <li key={f.id}>
              <span className={f.struckReason ? 'text-slate-500 line-through' : ''}>{f.direction === 'IN' ? 'In' : 'Out'} · {f.kind} · {f.volumeMl} ml · {dateTime(f.at)} · {f.by}</span>
              {f.struckReason ? <span className="ml-1 text-slate-500">entered in error: {f.struckReason}</span>
                : canWrite && <button type="button" className="ml-2 min-h-11 text-brand-700 hover:underline" onClick={() => strike(f.id!)}>Mark as error</button>}
            </li>
          ))}
        </ul>
      </Card>
    </div>
  )
}
