import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useDoctors, useFreeBeds } from '../shared'
import { Button, Card, ErrorNote, Field, Input, Select } from '../ui'

/** On the patient's page: admit to a free bed, or jump to the stay already running. */
export default function AdmitCard({ patientId }: { patientId: string }) {
  const navigate = useNavigate()
  const qc = useQueryClient()
  const stays = useQuery({
    queryKey: ['admissions', 'patient', patientId],
    queryFn: () => api<Schemas['AdmissionView'][]>(`/inpatient/admissions?patientId=${patientId}`),
  })
  const doctors = useDoctors()
  const beds = useFreeBeds()
  const [form, setForm] = useState({ doctorId: '', bedId: '', reason: '' })
  const admit = useMutation({
    mutationFn: () => api<Schemas['AdmissionView']>('/inpatient/admissions', { method: 'POST', body: { patientId, ...form } }),
    onSuccess: (a) => { qc.invalidateQueries({ queryKey: ['admissions'] }); navigate(`/inpatient/${a.id}`) },
    onError: () => qc.invalidateQueries({ queryKey: ['wards'] }),
  })
  const current = stays.data?.find((a) => a.status === 'ADMITTED')

  return (
    <Card title="Inpatient admission">
      <ErrorNote error={stays.error ?? admit.error} />
      {current ? (
        <p>
          Admitted to {current.wardName} bed {current.bedCode}.{' '}
          <Link className="font-medium text-brand-700 hover:underline" to={`/inpatient/${current.id}`}>Open the stay</Link>
        </p>
      ) : (
        <form className="grid gap-3 sm:grid-cols-2" onSubmit={(e) => { e.preventDefault(); admit.mutate() }}>
          <Field label="Admitting consultant">
            <Select value={form.doctorId} onChange={(e) => setForm({ ...form, doctorId: e.target.value })}>
              <option value="">Choose…</option>
              {doctors.data?.map((d) => <option key={d.id} value={d.id}>{d.fullName}</option>)}
            </Select>
          </Field>
          <Field label="Bed">
            <Select value={form.bedId} onChange={(e) => setForm({ ...form, bedId: e.target.value })}>
              <option value="">Choose…</option>
              {beds.map((b) => <option key={b.id} value={b.id}>{b.label}</option>)}
            </Select>
          </Field>
          <div className="sm:col-span-2">
            <Field label="Reason for admission"><Input value={form.reason} onChange={(e) => setForm({ ...form, reason: e.target.value })} /></Field>
          </div>
          <Button type="submit" disabled={!form.doctorId || !form.bedId || !form.reason.trim() || admit.isPending}>Admit</Button>
        </form>
      )}
    </Card>
  )
}
