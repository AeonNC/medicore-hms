import { zodResolver } from '@hookform/resolvers/zod'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { z } from 'zod'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

const NOT_CHOSEN = '-'

const schema = z.object({
  username: z.string().regex(/^[A-Za-z0-9._-]{3,50}$/, '3–50 letters, digits, dot, dash or underscore'),
  displayName: z.string().trim().min(1, 'Required').max(120),
  password: z.string().min(12, 'At least 12 characters').max(128),
  roles: z.array(z.string()).min(1, 'Pick at least one role'),
  // '' means every facility. There is no silent default: it is the widest grant.
  facilityId: z.string().refine((v) => v !== NOT_CHOSEN, 'Choose a facility'),
})

export default function Users() {
  const { can, me } = useAuth()
  const qc = useQueryClient()
  // The server sends 50 accounts at a time, by username.
  const [page, setPage] = useState(0)
  const users = useQuery({ queryKey: ['users', page], queryFn: () => api<Schemas['UserView'][]>(`/admin/users?page=${page}`) })
  const canCreate = can('user.manage') && can('role.assign')
  const roles = useQuery({ queryKey: ['roles'], enabled: canCreate, queryFn: () => api<Schemas['RoleView'][]>('/admin/roles') })

  const facilities = useQuery({ queryKey: ['facilities'], queryFn: () => api<Schemas['FacilityView'][]>('/org/facilities') })
  const facilityName = (id?: string) => (id ? facilities.data?.find((f) => f.id === id)?.name ?? 'Another facility' : 'All')

  const form = useForm({ resolver: zodResolver(schema), defaultValues: { roles: [] as string[], facilityId: NOT_CHOSEN } })
  const create = useMutation({
    mutationFn: (body: z.infer<typeof schema>) => api('/admin/users', { method: 'POST', body: { ...body, facilityId: body.facilityId || undefined } }),
    onSuccess: () => {
      form.reset()
      qc.invalidateQueries({ queryKey: ['users'] })
    },
  })
  const e = form.formState.errors

  const [temporary, setTemporary] = useState<{ username: string; password: string }>()
  const reset = useMutation({
    mutationFn: async ({ user, what }: { user: Schemas['UserView']; what: 'password' | '2fa' }) => {
      const result = await api<Schemas['TemporaryPassword'] | undefined>(`/admin/users/${user.id}/reset-${what}`, { method: 'POST' })
      setTemporary(result?.temporaryPassword ? { username: user.username!, password: result.temporaryPassword } : undefined)
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: ['users'] }),
  })

  return (
    <>
      <PageTitle>Users</PageTitle>
      <div className="space-y-6">
        {canCreate && (
          <Card title="Create user">
            <form onSubmit={form.handleSubmit((v) => create.mutate(v))} className="space-y-4" noValidate>
              <div className="grid gap-4 sm:grid-cols-3">
                <Field label="Username" error={e.username?.message}><Input autoComplete="off" {...form.register('username')} /></Field>
                <Field label="Full name" error={e.displayName?.message}><Input {...form.register('displayName')} /></Field>
                <Field label="Initial password" error={e.password?.message}><Input type="password" autoComplete="new-password" {...form.register('password')} /></Field>
                <Field label="Facility" error={e.facilityId?.message}>
                  <Select {...form.register('facilityId')}>
                    <option value={NOT_CHOSEN}>Choose…</option>
                    {facilities.data?.map((f) => <option key={f.id} value={f.id}>{f.name}</option>)}
                    <option value="">All facilities</option>
                  </Select>
                </Field>
              </div>
              <fieldset>
                <legend className="mb-2 text-sm font-medium text-slate-700">Roles</legend>
                <div className="flex flex-wrap gap-2">
                  {roles.data?.map((r) => (
                    <label key={r.code} className="flex h-11 items-center gap-2 rounded-lg px-3 ring-1 ring-slate-300 has-checked:bg-brand-50 has-checked:ring-brand-600">
                      <input type="checkbox" value={r.code} {...form.register('roles')} /> {r.name}
                    </label>
                  ))}
                </div>
                {e.roles && <p className="mt-1 text-sm text-red-700">{e.roles.message}</p>}
              </fieldset>
              <ErrorNote error={create.error} />
              <Button type="submit" disabled={create.isPending}>Create user</Button>
            </form>
          </Card>
        )}

        <Card>
          <ErrorNote error={users.error ?? reset.error} />
          {temporary && (
            <p role="status" className="mb-4 rounded-lg bg-amber-50 p-3 ring-1 ring-amber-200">
              Temporary password for <b>{temporary.username}</b>: <code data-testid="temporary-password" className="break-all">{temporary.password}</code>.
              Give it to them directly. It is shown only now, and they must change it at sign-in.
            </p>
          )}
          {users.isLoading ? <Skeleton /> : (
            <Table head={['Username', 'Name', 'Facility', 'Status', 'Last sign-in', '']} empty={users.data?.length === 0}>
              {users.data?.map((u) => (
                <tr key={u.id}>
                  {/* Usernames like demo.housekeeping_supervisor have no break points and would widen the table. */}
                  <td className="font-mono [overflow-wrap:anywhere]">{u.username}</td>
                  <td>{u.displayName}</td>
                  <td>{facilityName(u.facilityId)}</td>
                  <td><Badge tone={u.active ? 'green' : 'red'}>{u.active ? 'Active' : 'Inactive'}</Badge></td>
                  <td>{u.lastLoginAt ? new Date(u.lastLoginAt).toLocaleString('en-IN') : '—'}</td>
                  <td>
                    {can('user.manage') && u.id !== me?.id && (
                      <div className="flex flex-wrap justify-end gap-2">
                        <Button variant="secondary" onClick={() => confirm(`Reset the password of ${u.username}? Their sessions will end.`) && reset.mutate({ user: u, what: 'password' })}>Reset password</Button>
                        {u.twoFactorEnabled && <Button variant="danger" onClick={() => confirm(`Turn off two-factor sign-in for ${u.username}?`) && reset.mutate({ user: u, what: '2fa' })}>Reset 2FA</Button>}
                      </div>
                    )}
                  </td>
                </tr>
              ))}
            </Table>
          )}
          {(page > 0 || users.data?.length === 50) && (
            <div className="mt-4 flex flex-wrap items-center gap-3">
              <Button variant="secondary" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous page</Button>
              <Button variant="secondary" disabled={users.data?.length !== 50} onClick={() => setPage(page + 1)}>Next page</Button>
              <span className="text-sm text-slate-500">Page {page + 1}</span>
            </div>
          )}
        </Card>
      </div>
    </>
  )
}
