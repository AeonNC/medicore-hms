import { words } from '../words'
import { zodResolver } from '@hookform/resolvers/zod'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { z } from 'zod'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

const TYPES = ['CLINICAL', 'DIAGNOSTIC', 'SUPPORT', 'ADMINISTRATIVE'] as const
const schema = z.object({
  code: z.string().regex(/^[A-Z0-9_]{2,20}$/, '2–20 capital letters, digits or _'),
  name: z.string().trim().min(1, 'Required').max(120),
  type: z.enum(TYPES),
})

export default function Departments() {
  const { can } = useAuth()
  const qc = useQueryClient()
  const facilities = useQuery({ queryKey: ['facilities'], queryFn: () => api<Schemas['FacilityView'][]>('/org/facilities') })
  const [picked, setPicked] = useState<string>()
  const facilityId = picked ?? facilities.data?.[0]?.id
  const key = ['departments', facilityId]
  const departments = useQuery({
    queryKey: key,
    enabled: !!facilityId,
    queryFn: () => api<Schemas['DepartmentView'][]>(`/org/facilities/${facilityId}/departments`),
  })

  const form = useForm({ resolver: zodResolver(schema), defaultValues: { type: 'CLINICAL' as const } })
  const create = useMutation({
    mutationFn: (body: z.infer<typeof schema>) => api(`/org/facilities/${facilityId}/departments`, { method: 'POST', body }),
    onSuccess: () => {
      form.reset()
      qc.invalidateQueries({ queryKey: key })
    },
  })
  const remove = useMutation({
    mutationFn: (id: string) => api(`/org/departments/${id}`, { method: 'DELETE' }),
    onSuccess: () => qc.invalidateQueries({ queryKey: key }),
  })

  return (
    <>
      <PageTitle>Departments</PageTitle>
      <div className="space-y-6">
        {(facilities.data?.length ?? 0) > 1 && (
          <Field label="Facility">
            <Select value={facilityId} onChange={(e) => setPicked(e.target.value)}>
              {facilities.data?.map((f) => <option key={f.id} value={f.id}>{f.name}</option>)}
            </Select>
          </Field>
        )}

        {can('org.manage') && facilityId && (
          <Card title="Add department">
            <form onSubmit={form.handleSubmit((v) => create.mutate(v))} className="grid gap-4 sm:grid-cols-[10rem_1fr_12rem_auto] sm:items-end" noValidate>
              <Field label="Code" error={form.formState.errors.code?.message}><Input placeholder="CARD" {...form.register('code')} /></Field>
              <Field label="Name" error={form.formState.errors.name?.message}><Input placeholder="Cardiology" {...form.register('name')} /></Field>
              <Field label="Type">
                <Select {...form.register('type')}>{TYPES.map((t) => <option key={t} value={t}>{words(t)}</option>)}</Select>
              </Field>
              <Button type="submit" disabled={create.isPending}>Add</Button>
            </form>
            <div className="mt-3"><ErrorNote error={create.error} /></div>
          </Card>
        )}

        <Card>
          <ErrorNote error={departments.error ?? remove.error} />
          {departments.isLoading ? <Skeleton /> : (
            <Table head={['Code', 'Name', 'Type', '']} empty={departments.data?.length === 0}>
              {departments.data?.map((d) => (
                <tr key={d.id}>
                  <td className="font-mono">{d.code}</td>
                  <td>{d.name}</td>
                  <td><Badge>{d.type}</Badge></td>
                  <td className="text-right">
                    {can('org.manage') && (
                      <Button variant="danger" onClick={() => confirm(`Remove department "${d.name}"? It stays in the audit history.`) && remove.mutate(d.id!)}>
                        Remove
                      </Button>
                    )}
                  </td>
                </tr>
              ))}
            </Table>
          )}
        </Card>
      </div>
    </>
  )
}
