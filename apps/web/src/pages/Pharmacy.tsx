import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { ageSex, time, useFacilityId } from '../shared'
import { Badge, Card, ErrorNote, PageTitle, Skeleton, Table } from '../ui'

/** Pharmacy counter: prescriptions waiting to be dispensed (oldest first), including partly dispensed ones. */
export default function Pharmacy() {
  const facilityId = useFacilityId()
  const pending = useQuery({
    queryKey: ['pharmacy', 'pending', facilityId],
    enabled: !!facilityId,
    refetchInterval: 15_000,
    queryFn: () => api<Schemas['PendingView'][]>(`/pharmacy/prescriptions?facilityId=${facilityId}`),
  })
  return (
    <>
      <PageTitle>Pharmacy</PageTitle>
      <Card title={`Waiting: ${pending.data?.length ?? 0}`}>
        <ErrorNote error={pending.error} />
        {pending.isLoading ? <Skeleton /> : (
          <Table head={['Prescribed', 'Patient', 'Doctor', 'Drugs', 'Status']} empty={pending.data?.length === 0}>
            {pending.data?.map((p) => (
              <tr key={p.id}>
                <td>{time(p.createdAt)}</td>
                <td>
                  <Link className="font-medium text-brand-700 hover:underline" to={`/pharmacy/${p.id}`}>{p.patient?.name}</Link>
                  <span className="ml-2 text-slate-500">{p.patient && ageSex(p.patient)} · {p.patient?.mrn}</span>
                </td>
                <td>{p.prescriberName}</td>
                <td>{p.lines}</td>
                <td><Badge tone={p.status === 'ACTIVE' ? 'slate' : 'amber'}>{p.status === 'ACTIVE' ? 'New' : 'Partly dispensed'}</Badge></td>
              </tr>
            ))}
          </Table>
        )}
      </Card>
    </>
  )
}
