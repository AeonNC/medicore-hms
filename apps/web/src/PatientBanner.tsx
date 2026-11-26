import type { Schemas } from './api/client'
import { ageSex } from './shared'
import { Badge } from './ui'

/** Patient context shown at the top of every patient screen: identity, age/sex, MRN and allergies. */
export default function PatientBanner({ patient }: { patient: Schemas['PatientView'] }) {
  const allergies = patient.allergies?.filter((a) => a.active) ?? []
  return (
    <div className="mb-6 rounded-xl bg-white p-5 shadow-sm ring-1 ring-slate-200">
      <div className="flex flex-wrap items-baseline gap-x-4 gap-y-1">
        <h1 className="text-2xl font-semibold">{patient.givenName} {patient.familyName}</h1>
        <span className="text-slate-600">{ageSex(patient)}{patient.dobEstimated ? ' (approx.)' : ''}</span>
        <span className="font-mono text-slate-700">{patient.mrn}</span>
        {patient.restricted && <Badge tone="amber">Restricted record</Badge>}
      </div>
      <div className="mt-3 flex flex-wrap items-center gap-2">
        <span className="text-sm font-medium text-slate-600">Allergies:</span>
        {allergies.length === 0 ? <span className="text-sm text-slate-500">None recorded</span>
          : allergies.map((a) => <Badge key={a.id} tone="red">{a.substance} ({a.severity?.toLowerCase()})</Badge>)}
      </div>
    </div>
  )
}
