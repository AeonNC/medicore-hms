import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useState } from 'react'
import { type Schemas } from '../api/client'
import { Badge, Button, Card, ErrorNote, Field, Input, Skeleton, Table } from '../ui'
import { words } from '../words'
import { portal, setToken, whenEnded } from './client'

type SignedIn = { accessToken: string; name: string }

const when = (iso?: string) => (iso ? new Date(iso).toLocaleString('en-IN', { dateStyle: 'medium', timeStyle: 'short' }) : '—')
const day = (iso?: string) => (iso ? new Date(iso).toLocaleDateString('en-IN', { dateStyle: 'medium' }) : '—')
const rupees = (n?: number) => (n ?? 0).toLocaleString('en-IN', { style: 'currency', currency: 'INR' })
const PURPOSES: Record<string, string> = {
  SMS_WHATSAPP: 'Messages about my appointments and reports', ABDM_SHARING: 'Share my record through ABDM',
  RESEARCH: 'Use my information for research', TELECONSULTATION: 'Video consultations',
}

/** The patient portal: its own page, its own sign-in, and only the signed-in patient's own record. */
export default function Portal() {
  const [user, setUser] = useState<SignedIn>()
  const [ended, setEnded] = useState(false)
  const qc = useQueryClient()
  useEffect(() => whenEnded(() => { setToken(null); setUser(undefined); setEnded(true); qc.clear() }), [qc])
  const signedIn = (result: SignedIn) => { setToken(result.accessToken); setEnded(false); setUser(result) }
  const signOut = () => { setToken(null); setUser(undefined); qc.clear() }

  return (
    <div className="mx-auto max-w-3xl p-4 sm:p-6">
      <header className="mb-6 flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-semibold text-brand-700">MediCore patient portal</h1>
        {user && <div className="flex items-center gap-3"><span>{user.name}</span><Button variant="secondary" onClick={signOut}>Sign out</Button></div>}
      </header>
      {user ? <Records /> : <SignIn signedIn={signedIn} ended={ended} />}
    </div>
  )
}

type Way = 'code' | 'password' | 'sms'

function SignIn({ signedIn, ended }: { signedIn: (r: SignedIn) => void; ended: boolean }) {
  const [way, setWay] = useState<Way>('password')
  return (
    <Card title="Sign in">
      {ended && <p role="status" className="mb-3 rounded-lg bg-amber-50 p-3 text-amber-900">You were signed out. Please sign in again.</p>}
      <div className="mb-4 flex flex-wrap gap-2" role="group" aria-label="How to sign in">
        {([['password', 'I have a password'], ['code', 'I have a code from the hospital'], ['sms', 'Send me a code by SMS']] as [Way, string][]).map(([key, label]) => (
          <Button key={key} variant={way === key ? 'primary' : 'secondary'} aria-pressed={way === key} onClick={() => setWay(key)}>{label}</Button>
        ))}
      </div>
      {way === 'password' && <PasswordForm signedIn={signedIn} />}
      {way === 'code' && <CodeForm signedIn={signedIn} />}
      {way === 'sms' && <SmsForm signedIn={signedIn} />}
      <p className="mt-4 text-sm text-slate-500">
        Your hospital number is on your card and your bills. For a first code, show your identity at the reception desk.
      </p>
    </Card>
  )
}

function PasswordForm({ signedIn }: { signedIn: (r: SignedIn) => void }) {
  const [mrn, setMrn] = useState('')
  const [password, setPassword] = useState('')
  const go = useMutation({ mutationFn: () => portal<SignedIn>('/sign-in', { method: 'POST', body: { mrn, password } }), onSuccess: signedIn })
  return (
    <form className="grid max-w-sm gap-3" onSubmit={(e) => { e.preventDefault(); go.mutate() }}>
      <Field label="Hospital number"><Input required autoComplete="username" value={mrn} onChange={(e) => setMrn(e.target.value.toUpperCase())} /></Field>
      <Field label="Password"><Input required type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} /></Field>
      <ErrorNote error={go.error} />
      <Button type="submit" disabled={go.isPending}>Sign in</Button>
    </form>
  )
}

function CodeForm({ signedIn }: { signedIn: (r: SignedIn) => void }) {
  const [mrn, setMrn] = useState('')
  const [code, setCode] = useState('')
  const [password, setPassword] = useState('')
  const go = useMutation({ mutationFn: () => portal<SignedIn>('/activate', { method: 'POST', body: { mrn, code, password } }), onSuccess: signedIn })
  return (
    <form className="grid max-w-sm gap-3" onSubmit={(e) => { e.preventDefault(); go.mutate() }}>
      <Field label="Hospital number"><Input required value={mrn} onChange={(e) => setMrn(e.target.value.toUpperCase())} /></Field>
      <Field label="Code from the hospital"><Input required value={code} onChange={(e) => setCode(e.target.value.toUpperCase())} /></Field>
      <Field label="Choose a password (at least 10 characters)">
        <Input required type="password" minLength={10} autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} />
      </Field>
      <ErrorNote error={go.error} />
      <Button type="submit" disabled={go.isPending}>Set password and sign in</Button>
    </form>
  )
}

function SmsForm({ signedIn }: { signedIn: (r: SignedIn) => void }) {
  const [mrn, setMrn] = useState('')
  const [phone, setPhone] = useState('')
  const [code, setCode] = useState('')
  const [password, setPassword] = useState('')
  const ask = useMutation({ mutationFn: () => portal('/sms-code', { method: 'POST', body: { mrn, phone } }) })
  const go = useMutation({
    mutationFn: () => portal<SignedIn>('/sms-sign-in', { method: 'POST', body: { mrn, code, password: password || undefined } }),
    onSuccess: signedIn,
  })
  return (
    <div className="grid max-w-sm gap-3">
      <form className="grid gap-3" onSubmit={(e) => { e.preventDefault(); ask.mutate() }}>
        <Field label="Hospital number"><Input required value={mrn} onChange={(e) => setMrn(e.target.value.toUpperCase())} /></Field>
        <Field label="Mobile number we have for you"><Input required type="tel" value={phone} onChange={(e) => setPhone(e.target.value)} /></Field>
        <ErrorNote error={ask.error} />
        <Button type="submit" variant="secondary" disabled={ask.isPending}>Send the code</Button>
      </form>
      {ask.isSuccess && <p role="status" className="rounded-lg bg-green-50 p-3 text-green-800">If the details match, a code has been sent to that phone.</p>}
      <form className="grid gap-3" onSubmit={(e) => { e.preventDefault(); go.mutate() }}>
        <Field label="Code from the SMS"><Input required inputMode="numeric" value={code} onChange={(e) => setCode(e.target.value)} /></Field>
        <Field label="Choose a password for next time (optional)">
          <Input type="password" minLength={10} autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} />
        </Field>
        <ErrorNote error={go.error} />
        <Button type="submit" disabled={go.isPending}>Sign in with the code</Button>
      </form>
    </div>
  )
}

function Records() {
  return (
    <div className="space-y-6">
      <Appointments />
      <Reports />
      <Bills />
      <Consents />
    </div>
  )
}

function Appointments() {
  const list = useQuery({ queryKey: ['appointments'], queryFn: () => portal<Schemas['PortalAppointment'][]>('/appointments') })
  return (
    <Card title="Appointments">
      <ErrorNote error={list.error} />
      {list.isLoading ? <Skeleton /> : (
        <Table head={['When', 'Doctor', 'Status']} empty={list.data?.length === 0}>
          {list.data?.map((a) => <tr key={a.id}><td>{when(a.at)}</td><td>{a.doctor}</td><td><Badge>{words(a.status!)}</Badge></td></tr>)}
        </Table>
      )}
    </Card>
  )
}

function Reports() {
  const list = useQuery({ queryKey: ['reports'], queryFn: () => portal<Schemas['PortalReport'][]>('/reports') })
  return (
    <Card title="Reports">
      <p className="mb-3 text-sm text-slate-500">Reports appear here once a doctor has checked them. Please talk to your doctor about what they mean.</p>
      <ErrorNote error={list.error} />
      {list.isLoading && <Skeleton />}
      {list.data?.length === 0 && <p className="text-slate-500">No reports yet.</p>}
      {list.data?.map((r) => (
        <details key={`${r.kind}${r.reference}`} className="border-b border-slate-100">
          <summary className="flex min-h-11 cursor-pointer flex-wrap items-center gap-x-3 font-medium">{r.title} <span className="font-normal text-slate-500">{day(r.date)} · {r.reference}</span></summary>
          <dl className="mb-3 grid gap-x-4 gap-y-2 sm:grid-cols-[12rem_1fr]">
            {r.lines?.map((l) => (
              <div key={l.label} className="contents">
                <dt className="font-medium">{l.label}</dt>
                <dd>{l.value}{l.note && <div className="text-sm text-slate-500">{l.note}</div>}</dd>
              </div>
            ))}
          </dl>
        </details>
      ))}
    </Card>
  )
}

function Bills() {
  const qc = useQueryClient()
  const list = useQuery({ queryKey: ['bills'], queryFn: () => portal<Schemas['PortalBill'][]>('/bills') })
  const [paying, setPaying] = useState<Schemas['PaymentStarted']>()
  const start = useMutation({ mutationFn: (id: string) => portal<Schemas['PaymentStarted']>(`/bills/${id}/pay`, { method: 'POST' }), onSuccess: setPaying })
  const confirm = useMutation({
    mutationFn: () => portal(`/payments/${paying!.intentId}/demo-confirm`, { method: 'POST' }),
    onSuccess: () => { setPaying(undefined); void qc.invalidateQueries({ queryKey: ['bills'] }) },
  })
  return (
    <Card title="Bills">
      <ErrorNote error={list.error ?? start.error ?? confirm.error} />
      {paying && (
        <div className="mb-4 rounded-lg bg-amber-50 p-3 ring-1 ring-amber-200">
          <p className="mb-2 font-medium text-amber-900">Demonstration payment page. No real money moves.</p>
          <p className="mb-2">Pay {rupees(paying.amount)}?</p>
          <div className="flex gap-2">
            <Button onClick={() => confirm.mutate()} disabled={confirm.isPending}>Confirm demo payment</Button>
            <Button variant="secondary" onClick={() => setPaying(undefined)}>Cancel</Button>
          </div>
        </div>
      )}
      {list.isLoading && <Skeleton />}
      {list.data?.length === 0 && <p className="text-slate-500">No bills yet.</p>}
      {list.data?.map((b) => (
        <details key={b.id} className="border-b border-slate-100">
          <summary className="flex min-h-11 cursor-pointer flex-wrap items-center gap-x-3 font-medium">
            {b.number} <span className="font-normal text-slate-500">{day(b.date)} · {rupees(b.total)}</span> <Badge tone={b.status === 'PAID' ? 'green' : 'amber'}>{b.status === 'PAID' ? 'Paid' : 'To pay'}</Badge>
          </summary>
          <ul className="mb-2">{b.lines?.map((l, i) => <li key={i}>{l.description} × {l.quantity}: {rupees(l.amount)}</li>)}</ul>
          {b.receipts?.map((r) => <p key={r.number} className="text-sm text-slate-500">Receipt {r.number}: {rupees(r.amount)} on {day(r.at)}</p>)}
          {b.status === 'FINAL' && <div className="my-3"><Button onClick={() => start.mutate(b.id!)} disabled={start.isPending}>Pay {rupees((b.total ?? 0) - (b.paid ?? 0))} now</Button></div>}
        </details>
      ))}
    </Card>
  )
}

function Consents() {
  const qc = useQueryClient()
  const list = useQuery({ queryKey: ['consents'], queryFn: () => portal<Schemas['PortalConsent'][]>('/consents') })
  const done = () => qc.invalidateQueries({ queryKey: ['consents'] })
  const give = useMutation({ mutationFn: (purpose: string) => portal('/consents', { method: 'POST', body: { purpose, granted: true } }), onSuccess: done })
  const withdraw = useMutation({ mutationFn: (id: string) => portal(`/consents/${id}/withdraw`, { method: 'POST' }), onSuccess: done })
  const current = (purpose: string) => list.data?.find((c) => c.purpose === purpose)
  return (
    <Card title="My choices">
      <ErrorNote error={list.error ?? give.error ?? withdraw.error} />
      <ul className="space-y-3">
        {Object.entries(PURPOSES).map(([purpose, label]) => {
          const c = current(purpose)
          return (
            <li key={purpose} className="flex flex-wrap items-center justify-between gap-3">
              <span>{label}: <b>{c?.active ? 'Yes' : 'No'}</b></span>
              {c?.active
                ? <Button variant="secondary" aria-label={`Withdraw: ${label}`} onClick={() => withdraw.mutate(c.id!)}>Withdraw</Button>
                : <Button variant="secondary" aria-label={`Allow: ${label}`} onClick={() => give.mutate(purpose)}>Allow</Button>}
            </li>
          )
        })}
      </ul>
    </Card>
  )
}
