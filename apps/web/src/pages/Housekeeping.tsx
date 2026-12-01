import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, type Schemas } from '../api/client'
import { dateTime, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, PageTitle, Select, Skeleton, Table } from '../ui'

export default function Housekeeping() {
  const facilityId = useFacilityId()
  const qc = useQueryClient()
  const tasks = useQuery({
    queryKey: ['cleaning', facilityId], enabled: !!facilityId, refetchInterval: 30_000,
    queryFn: () => api<Schemas['HousekeepingTaskView'][]>(`/housekeeping/tasks?facilityId=${facilityId}`),
  })
  const staff = useQuery({ queryKey: ['staff'], queryFn: () => api<Schemas['StaffView'][]>('/staff') })
  const people = staff.data?.filter((s) => s.facilityId === facilityId && s.active) ?? []
  const done = () => qc.invalidateQueries({ queryKey: ['cleaning'] })
  const assign = useMutation({
    mutationFn: ({ id, staffId }: { id: string; staffId: string }) => api(`/housekeeping/tasks/${id}/assign`, { method: 'POST', body: { staffId } }),
    onSuccess: done,
  })
  const finish = useMutation({ mutationFn: (id: string) => api(`/housekeeping/tasks/${id}/done`, { method: 'POST' }), onSuccess: done })

  return (
    <>
      <PageTitle>Housekeeping</PageTitle>
      <Card title="Beds to clean">
        <ErrorNote error={tasks.error ?? assign.error ?? finish.error} />
        {tasks.isLoading ? <Skeleton /> : (
          <Table head={['Bed', 'Waiting since', 'Who', 'Status', '']} empty={tasks.data?.length === 0}>
            {tasks.data?.map((t) => {
              const waiting = t.status === 'OPEN' || t.status === 'ASSIGNED'
              const name = `${t.wardName} ${t.bedCode}`
              return (
                <tr key={t.id}>
                  <td className="font-medium">{t.wardName} · {t.bedCode}</td>
                  <td>{dateTime(t.raisedAt)}</td>
                  <td>
                    {waiting ? (
                      <Select aria-label={`Give ${name} to`} value="" onChange={(e) => e.target.value && assign.mutate({ id: t.id!, staffId: e.target.value })}>
                        <option value="">{t.assignedTo ?? 'Choose'}</option>
                        {people.map((s) => <option key={s.id} value={s.id}>{s.fullName}</option>)}
                      </Select>
                    ) : t.doneBy ?? t.assignedTo ?? '—'}
                  </td>
                  <td>
                    <Badge tone={waiting ? 'amber' : 'green'}>
                      {t.status === 'OPEN' ? 'Waiting' : t.status === 'ASSIGNED' ? 'Assigned' : t.status === 'DONE' ? 'Cleaned' : 'Closed from bed board'}
                    </Badge>
                  </td>
                  <td className="text-right">
                    {waiting && <Button aria-label={`Cleaned: ${name}`} onClick={() => finish.mutate(t.id!)} disabled={finish.isPending}>Cleaned, bed is free</Button>}
                  </td>
                </tr>
              )
            })}
          </Table>
        )}
      </Card>
    </>
  )
}
