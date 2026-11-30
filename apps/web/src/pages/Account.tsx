import { zodResolver } from '@hookform/resolvers/zod'
import { useMutation } from '@tanstack/react-query'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { z } from 'zod'
import { api, changePassword, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { Button, Card, ErrorNote, Field, Input, PageTitle } from '../ui'

/** The user's own password and two-factor sign-in. Also the only screen while either still has to be set up. */
export default function Account() {
  const { me } = useAuth()
  if (me?.setupRequired === 'PASSWORD') {
    return <><PageTitle>Change your password</PageTitle><p className="mb-4">Your password is temporary. Choose your own to continue.</p><PasswordCard /></>
  }
  if (me?.setupRequired === 'TWO_FACTOR') {
    return <><PageTitle>Set up two-factor sign-in</PageTitle><p className="mb-4">Your role requires it before you can continue.</p><TwoFactorCard /></>
  }
  return (
    <>
      <PageTitle>My account</PageTitle>
      <div className="max-w-xl space-y-6">
        <PasswordCard />
        <TwoFactorCard />
      </div>
    </>
  )
}

const passwords = z.object({
  currentPassword: z.string().min(1, 'Enter your current password').max(200),
  newPassword: z.string().min(12, 'At least 12 characters').max(128),
  repeat: z.string(),
}).refine((v) => v.newPassword === v.repeat, { path: ['repeat'], message: 'The passwords do not match' })

function PasswordCard() {
  const { reload } = useAuth()
  const form = useForm({ resolver: zodResolver(passwords), defaultValues: { currentPassword: '', newPassword: '', repeat: '' } })
  const change = useMutation({
    mutationFn: (v: z.infer<typeof passwords>) => changePassword(v.currentPassword, v.newPassword),
    onSuccess: async () => {
      form.reset()
      await reload()
    },
  })
  const e = form.formState.errors

  return (
    <Card title="Password">
      <form onSubmit={form.handleSubmit((v) => change.mutate(v))} className="max-w-sm space-y-4" noValidate>
        <Field label="Current password" error={e.currentPassword?.message}><Input type="password" autoComplete="current-password" {...form.register('currentPassword')} /></Field>
        <Field label="New password" error={e.newPassword?.message}><Input type="password" autoComplete="new-password" {...form.register('newPassword')} /></Field>
        <Field label="Repeat new password" error={e.repeat?.message}><Input type="password" autoComplete="new-password" {...form.register('repeat')} /></Field>
        <ErrorNote error={change.error} />
        {change.isSuccess && <p role="status" className="text-green-800">Password changed. Other sessions were signed out.</p>}
        <Button type="submit" disabled={change.isPending}>{change.isPending ? 'Changing…' : 'Change password'}</Button>
      </form>
    </Card>
  )
}

function TwoFactorCard() {
  const { me, reload } = useAuth()
  const [password, setPassword] = useState('')
  const [code, setCode] = useState('')
  const setup = useMutation({
    mutationFn: () => api<Schemas['Enrolment']>('/auth/2fa/setup', { method: 'POST', body: { password } }),
    onSuccess: () => setPassword(''),
  })
  const enable = useMutation({
    mutationFn: () => api<Schemas['RecoveryCodes']>('/auth/2fa/enable', { method: 'POST', body: { code } }),
    onSuccess: () => setCode(''),
  })
  const disable = useMutation({
    mutationFn: () => api('/auth/2fa/disable', { method: 'POST', body: { password, code } }),
    onSuccess: async () => {
      setPassword('')
      setCode('')
      await reload()
    },
  })

  // Shown once; the account is reloaded only after the user says they have them.
  if (enable.data) {
    return (
      <Card title="Recovery codes">
        <p className="mb-3">Save these somewhere safe. Each works once if you lose your phone. They are not shown again.</p>
        <ul data-testid="recovery-codes" className="mb-4 grid gap-1 font-mono sm:grid-cols-2">
          {enable.data.recoveryCodes?.map((c) => <li key={c}>{c}</li>)}
        </ul>
        <Button onClick={async () => { await reload(); enable.reset(); setup.reset() }}>I have saved these codes</Button>
      </Card>
    )
  }

  const passwordField = (
    <Field label="Your password"><Input type="password" autoComplete="current-password" value={password} onChange={(e) => setPassword(e.target.value)} required /></Field>
  )
  const codeField = (label: string) => (
    <Field label={label}><Input inputMode="text" autoComplete="one-time-code" value={code} onChange={(e) => setCode(e.target.value)} required /></Field>
  )

  return (
    <Card title="Two-factor sign-in">
      {me?.twoFactorEnabled ? (
        <form className="max-w-sm space-y-4" onSubmit={(e) => { e.preventDefault(); disable.mutate() }}>
          <p className="text-green-800">Two-factor sign-in is on.</p>
          {passwordField}
          {codeField('Code from the app, or a recovery code')}
          <ErrorNote error={disable.error} />
          <Button type="submit" variant="danger" disabled={disable.isPending}>Turn off</Button>
        </form>
      ) : setup.data ? (
        <form className="max-w-sm space-y-4" onSubmit={(e) => { e.preventDefault(); enable.mutate() }}>
          <p>In your authenticator app, add an account and type this key (time based):</p>
          <p data-testid="totp-secret" className="font-mono text-xl break-all">{setup.data.secret?.match(/.{1,4}/g)?.join(' ')}</p>
          <p className="text-sm text-slate-600">On this phone? <a className="text-brand-700 underline" href={setup.data.otpauthUri}>Open your authenticator app</a></p>
          {codeField('Code from the app')}
          <ErrorNote error={enable.error} />
          <Button type="submit" disabled={enable.isPending}>Turn on</Button>
        </form>
      ) : (
        <form className="max-w-sm space-y-4" onSubmit={(e) => { e.preventDefault(); setup.mutate() }}>
          <p>Off. Turn it on to ask for a code from your phone at each sign-in.</p>
          {passwordField}
          <ErrorNote error={setup.error} />
          <Button type="submit" disabled={setup.isPending}>Set up two-factor</Button>
        </form>
      )}
    </Card>
  )
}
