import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { ageSex, dateTime, useFacilityId } from '../shared'
import { Card, ErrorNote, PageTitle, Skeleton, Table } from '../ui'

/** Everyone currently admitted at the facility. */
export default function Inpatients() {
  const facilityId = useFacilityId()
  const list = useQuery({
    queryKey: ['admissions', facilityId],
    enabled: !!facilityId,
    refetchInterval: 30_000,
    queryFn: () => api<Schemas['AdmissionView'][]>(`/inpatient/admissions?facilityId=${facilityId}`),
  })

  return (
    <>
      <PageTitle>Inpatients</PageTitle>
      <Card>
        <ErrorNote error={list.error} />
        {list.isLoading ? <Skeleton /> : (
          <Table head={['Bed', 'Patient', 'Doctor', 'Admitted', 'Reason']} empty={list.data?.length === 0}>
            {list.data?.map((a) => (
              <tr key={a.id}>
                <td>{a.wardName} · <b>{a.bedCode}</b></td>
                <td>
                  <Link className="font-medium text-brand-700 hover:underline" to={`/inpatient/${a.id}`}>{a.patient?.name}</Link>
                  <span className="ml-2 text-slate-500">{a.patient && ageSex(a.patient)}</span>
                </td>
                <td>{a.doctorName}</td>
                <td>{dateTime(a.admittedAt)}</td>
                <td>{a.reason}</td>
              </tr>
            ))}
          </Table>
        )}
      </Card>
    </>
  )
}
