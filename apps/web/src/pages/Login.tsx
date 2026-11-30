import { zodResolver } from '@hookform/resolvers/zod'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Navigate, useNavigate } from 'react-router'
import { z } from 'zod'
import { ApiError } from '../api/client'
import { useAuth } from '../auth'
import { Button, Card, ErrorNote, Field, Input } from '../ui'

const schema = z.object({
  username: z.string().trim().min(1, 'Enter your username').max(100),
  password: z.string().min(1, 'Enter your password').max(200),
  code: z.string().trim().max(40).optional(),
})

export default function Login() {
  const { me, login } = useAuth()
  const navigate = useNavigate()
  const [error, setError] = useState<unknown>()
  const [needsCode, setNeedsCode] = useState(false)
  const { register, handleSubmit, formState } = useForm({ resolver: zodResolver(schema) })

  if (me) return <Navigate to="/" replace />

  const onSubmit = handleSubmit(async ({ username, password, code }) => {
    setError(undefined)
    try {
      await login(username, password, code || undefined)
      navigate('/')
    } catch (e) {
      if (e instanceof ApiError && e.code === 'MFA_REQUIRED') setNeedsCode(true)
      else setError(e)
    }
  })

  return (
    <div className="grid min-h-screen place-items-center p-4">
      <div className="w-full max-w-sm">
        <h1 className="mb-6 text-center text-2xl font-bold text-brand-700">MediCore HMS</h1>
        <Card>
          <form onSubmit={onSubmit} className="space-y-4" noValidate>
            <Field label="Username" error={formState.errors.username?.message}>
              <Input autoComplete="username" autoFocus {...register('username')} />
            </Field>
            <Field label="Password" error={formState.errors.password?.message}>
              <Input type="password" autoComplete="current-password" {...register('password')} />
            </Field>
            {needsCode && (
              <Field label="Code from your authenticator app">
                <Input autoComplete="one-time-code" autoFocus {...register('code')} />
                <span className="block text-sm text-slate-600">Lost your phone? Type a recovery code.</span>
              </Field>
            )}
            <ErrorNote error={error} />
            <Button type="submit" className="w-full" disabled={formState.isSubmitting}>
              {formState.isSubmitting ? 'Signing in…' : 'Sign in'}
            </Button>
          </form>
        </Card>
      </div>
    </div>
  )
}
