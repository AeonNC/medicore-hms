import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'

/** Doses whose round time has passed with nothing charted. */
export default function OverdueDoses({ facilityId }: { facilityId?: string }) {
  const doses = useQuery({
    queryKey: ['overdue-doses', facilityId],
    enabled: !!facilityId,
    refetchInterval: 60_000,
    queryFn: () => api<Schemas['OverdueDose'][]>(`/inpatient/admissions/overdue-doses?facilityId=${facilityId}`),
  })
  if (!doses.data?.length) return null
  return (
    <section className="mb-6 rounded-xl bg-amber-50 p-5 ring-1 ring-amber-300">
      <h2 className="mb-3 text-xl font-semibold text-amber-900">Doses not charted ({doses.data.length})</h2>
      <ul className="space-y-2">
        {doses.data.map((d, i) => (
          <li key={i}>
            <b>{d.wardName} · {d.bedCode}</b> · <Link className="text-brand-700 underline" to={`/inpatient/${d.admissionId}`}>{d.patient?.name}</Link>
            {' '}· {d.drugName} {d.dose} {d.frequency} · {d.missed} missed in the last day
          </li>
        ))}
      </ul>
    </section>
  )
}
