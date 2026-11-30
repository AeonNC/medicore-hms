import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { dateTime, surgeryStatus, surgeryTone, time, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton } from '../ui'

type S = Schemas['SurgeryView']

const STAGES = { PREOP: 'Before theatre', SIGN_IN: 'Sign in (before anaesthesia)', TIME_OUT: 'Time out (before incision)', SIGN_OUT: 'Sign out (before leaving)' } as const
const KINDS = { OPERATION: 'Operation note', ANAESTHESIA: 'Anaesthesia note' } as const

/** One operation: checklists in order, then notes. Only what can be done now is offered. */
export default function Surgery() {
  const { id } = useParams()
  const { can } = useAuth()
  const qc = useQueryClient()
  const surgery = useQuery({ queryKey: ['surgery', id], queryFn: () => api<S>(`/theatre/surgeries/${id}`) })
  const items = useQuery({ queryKey: ['ot-checklists'], queryFn: () => api<Record<string, string[]>>('/theatre/checklists') })
  const act = useMutation({
    mutationFn: ({ path, method = 'POST', body }: { path: string; method?: string; body?: unknown }) => api<S>(`/theatre/surgeries/${id}/${path}`, { method, body }),
    onSuccess: (s) => qc.setQueryData(['surgery', id], s),
  })

  if (surgery.isLoading) return <Skeleton />
  if (!surgery.data) return <ErrorNote error={surgery.error} />
  const s = surgery.data
  const done = new Set(s.checklists?.map((c) => c.stage))
  const open = (stage: string) => !done.has(stage as never) && can('ot.checklist') && s.status === (stage === 'SIGN_OUT' ? 'IN_PROGRESS' : 'BOOKED')
  const cancel = () => {
    const reason = prompt('Why is this operation cancelled?')?.trim()
    if (reason) act.mutate({ path: 'cancel', body: { reason } })
  }

  return (
    <>
      <PageTitle>{s.procedureName} · {s.patient?.name}</PageTitle>
      <div className="mb-4 flex flex-wrap items-center gap-3">
        <Badge tone={surgeryTone(s.status)}>{surgeryStatus[s.status!]}</Badge>
        {s.urgency === 'EMERGENCY' && <Badge tone="red">emergency</Badge>}
        <span className="font-mono">{s.surgeryNumber}</span>
        <span className="text-slate-600">{s.theatreName} · {dateTime(s.startsAt)} – {time(s.endsAt)} · surgeon {s.surgeonName} · anaesthetist {s.anaesthetist}</span>
        {s.cancelReason && <span className="text-slate-600">· {s.cancelReason}</span>}
        {can('encounter.read') && <Link className="text-brand-700 underline" to={`/encounters/${s.encounterId}`}>Patient's visit</Link>}
      </div>
      <ErrorNote error={act.error} />
      <div className="mb-4 flex flex-wrap gap-2">
        {s.status === 'BOOKED' && can('ot.note') && <Button onClick={() => act.mutate({ path: 'start' })}>Start operation</Button>}
        {s.status === 'IN_PROGRESS' && can('ot.note') && <Button onClick={() => act.mutate({ path: 'finish' })}>Operation finished, to recovery</Button>}
        {s.status === 'RECOVERY' && can('ot.note') && <Button onClick={() => act.mutate({ path: 'complete' })}>Leave recovery</Button>}
        {s.status === 'BOOKED' && can('ot.book') && <Button variant="danger" onClick={cancel}>Cancel operation</Button>}
      </div>
      <div className="space-y-6">
        {s.status === 'BOOKED' && can('ot.book') && <Move surgery={s} move={(body) => act.mutate({ path: 'slot', method: 'PUT', body })} />}
        <div className="grid gap-6 lg:grid-cols-2">
          {Object.entries(STAGES).map(([stage, title]) => {
            const recorded = s.checklists?.find((c) => c.stage === stage)
            return (
              <Card key={stage} title={title}>
                {recorded ? (
                  <>
                    <ul className="list-disc pl-5">{recorded.items?.map((i) => <li key={i}>{i}</li>)}</ul>
                    <p className="mt-2 text-sm text-slate-600">Confirmed by {recorded.by}, {dateTime(recorded.at)}</p>
                  </>
                ) : open(stage) ? (
                  <Checklist items={items.data?.[stage] ?? []} title={title} confirm={(confirmed) => act.mutate({ path: 'checklist', body: { stage, confirmed } })} />
                ) : <p className="text-slate-500">Not yet</p>}
              </Card>
            )
          })}
        </div>
        <Card title="Notes">
          {s.notes?.length === 0 && <p className="mb-3 text-slate-500">None written</p>}
          <ul className="mb-3 space-y-3">
            {s.notes?.map((n, i) => (
              <li key={i}><b>{KINDS[n.kind!]}</b> <span className="text-sm text-slate-600">{n.by}, {dateTime(n.at)}</span><p className="whitespace-pre-wrap">{n.text}</p></li>
            ))}
          </ul>
          {can('ot.note') && ['IN_PROGRESS', 'RECOVERY', 'COMPLETED'].includes(s.status!) && <NoteForm save={(body) => act.mutateAsync({ path: 'notes', body })} />}
        </Card>
      </div>
    </>
  )
}

function Checklist({ items, title, confirm }: { items: string[]; title: string; confirm: (c: string[]) => void }) {
  const [ticked, setTicked] = useState<string[]>([])
  return (
    <form onSubmit={(e) => { e.preventDefault(); confirm(ticked) }}>
      {items.map((i) => (
        <label key={i} className="flex min-h-11 items-center gap-2">
          <input type="checkbox" className="size-5" checked={ticked.includes(i)} onChange={(e) => setTicked(e.target.checked ? [...ticked, i] : ticked.filter((x) => x !== i))} /> {i}
        </label>
      ))}
      <Button type="submit" variant="secondary" className="mt-2" aria-label={`Confirm ${title}`} disabled={!items.length || ticked.length !== items.length}>Confirm all</Button>
    </form>
  )
}

function NoteForm({ save }: { save: (body: unknown) => Promise<unknown> }) {
  const [kind, setKind] = useState('OPERATION')
  const [text, setText] = useState('')
  return (
    <form className="space-y-3" onSubmit={(e) => { e.preventDefault(); save({ kind, text }).then(() => setText('')).catch(() => undefined) }}>
      <Select className="max-w-60" aria-label="Note type" value={kind} onChange={(e) => setKind(e.target.value)}>
        {Object.entries(KINDS).map(([k, label]) => <option key={k} value={k}>{label}</option>)}
      </Select>
      <textarea rows={4} aria-label="Note text" className="w-full rounded-lg border border-slate-300 p-3" value={text} onChange={(e) => setText(e.target.value)} />
      <Button type="submit" variant="secondary" disabled={!text.trim()}>Add note</Button>
      <p className="text-sm text-slate-600">Notes cannot be edited. To correct one, add another.</p>
    </form>
  )
}

function Move({ surgery, move }: { surgery: S; move: (body: unknown) => void }) {
  const facilityId = useFacilityId()
  const theatres = useQuery({ queryKey: ['theatres', facilityId], enabled: !!facilityId, queryFn: () => api<Schemas['TheatreView'][]>(`/theatre/theatres?facilityId=${facilityId}`) })
  const [theatreId, setTheatreId] = useState(surgery.theatreId!)
  const [start, setStart] = useState('')
  const minutes = Math.round((new Date(surgery.endsAt!).getTime() - new Date(surgery.startsAt!).getTime()) / 60_000)
  return (
    <Card title="Move this booking">
      <form className="flex flex-wrap items-end gap-3" onSubmit={(e) => { e.preventDefault(); move({ theatreId, start: new Date(start).toISOString(), minutes }) }}>
        <Field label="Theatre"><Select value={theatreId} onChange={(e) => setTheatreId(e.target.value)}>{theatres.data?.map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</Select></Field>
        <Field label="New date and time"><Input type="datetime-local" value={start} onChange={(e) => setStart(e.target.value)} /></Field>
        <Button type="submit" variant="secondary" disabled={!start}>Move</Button>
      </form>
    </Card>
  )
}
