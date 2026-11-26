import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { ageSex, time, useFacilityId } from '../shared'
import { Badge, Card, ErrorNote, PageTitle, Skeleton, Table } from '../ui'

const priorityTone = { IMMEDIATE: 'red', URGENT: 'amber', STANDARD: 'green' } as const

/** Nursing station: today's checked-in patients, those still needing triage first. */
export default function Triage() {
  const facilityId = useFacilityId()
  const list = useQuery({
    queryKey: ['encounters', facilityId],
    enabled: !!facilityId,
    refetchInterval: 15_000,
    queryFn: () => api<Schemas['EncounterSummary'][]>(`/encounters?facilityId=${facilityId}`),
  })
  const open = (list.data ?? []).filter((e) => e.status === 'OPEN')
    .sort((a, b) => Number(a.hasVitals) - Number(b.hasVitals) || (a.startedAt ?? '').localeCompare(b.startedAt ?? ''))

  return (
    <>
      <PageTitle>Triage &amp; vitals</PageTitle>
      <Card>
        <ErrorNote error={list.error} />
        {list.isLoading ? <Skeleton /> : (
          <Table head={['Arrived', 'Patient', 'Doctor', 'Priority', 'Vitals']} empty={open.length === 0}>
            {open.map((e) => (
              <tr key={e.id}>
                <td>{time(e.startedAt)}</td>
                <td>
                  <Link className="font-medium text-brand-700 hover:underline" to={`/encounters/${e.id}`}>{e.patient?.name}</Link>
                  <span className="ml-2 text-slate-500">{e.patient && ageSex(e.patient)}</span>
                  {e.chiefComplaint && <div className="text-sm text-slate-600">{e.chiefComplaint}</div>}
                </td>
                <td>{e.doctorName}</td>
                <td>{e.triagePriority ? <Badge tone={priorityTone[e.triagePriority]}>{e.triagePriority}</Badge> : <Badge>Not triaged</Badge>}</td>
                <td>{e.hasVitals ? <Badge tone="green">Recorded</Badge> : <Badge tone="amber">Pending</Badge>}</td>
              </tr>
            ))}
          </Table>
        )}
      </Card>
    </>
  )
}
