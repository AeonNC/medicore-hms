import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { inr, todayISO, useFacilityId } from '../shared'
import { Card, ErrorNote, Field, Input, PageTitle, Skeleton, Table } from '../ui'

const Stat = ({ label, value }: { label: string; value: string | number }) => (
  <div className="rounded-xl bg-white p-5 shadow-sm ring-1 ring-slate-200">
    <div className="text-sm text-slate-500">{label}</div>
    <div className="mt-1 text-3xl font-semibold tabular-nums">{value}</div>
  </div>
)

/** OPD day at a glance for reception, doctors and administrators. Refreshes every 30 seconds. */
export default function Dashboard() {
  const facilityId = useFacilityId()
  const [date, setDate] = useState(todayISO())
  const d = useQuery({
    queryKey: ['dashboard', facilityId, date],
    enabled: !!facilityId,
    refetchInterval: 30_000,
    queryFn: () => api<Schemas['OpdDashboard']>(`/dashboard/opd?facilityId=${facilityId}&date=${date}`),
  })
  const byStatus = d.data?.appointmentsByStatus ?? {}
  const total = Object.values(byStatus).reduce((a, b) => a + b, 0)

  return (
    <>
      <PageTitle>OPD dashboard</PageTitle>
      <div className="space-y-6">
        <div className="max-w-xs"><Field label="Date"><Input type="date" value={date} onChange={(e) => setDate(e.target.value)} /></Field></div>
        <ErrorNote error={d.error} />
        {d.isLoading ? <Skeleton /> : d.data && (
          <>
            <div className="grid grid-cols-2 gap-4 lg:grid-cols-4">
              <Stat label="Appointments" value={total} />
              <Stat label="Walk-ins" value={d.data.walkIns ?? 0} />
              <Stat label="Waiting now" value={d.data.waiting ?? 0} />
              <Stat label="Visits finished" value={d.data.visitsFinished ?? 0} />
              <Stat label="Collected" value={inr(d.data.collectedTotal)} />
              {Object.entries(d.data.collectionsByMode ?? {}).map(([mode, amount]) => <Stat key={mode} label={`via ${mode}`} value={inr(amount)} />)}
              {['NO_SHOW', 'CANCELLED'].map((s) => <Stat key={s} label={s.replace('_', '-').toLowerCase()} value={byStatus[s] ?? 0} />)}
            </div>
            <Card title="Doctors">
              <Table head={['Doctor', 'Waiting', 'Seen']} empty={!d.data.doctors?.length}>
                {d.data.doctors?.map((doc) => (
                  <tr key={doc.doctorId}><td>{doc.doctorName}</td><td className="tabular-nums">{doc.waiting}</td><td className="tabular-nums">{doc.seen}</td></tr>
                ))}
              </Table>
            </Card>
          </>
        )}
      </div>
    </>
  )
}
