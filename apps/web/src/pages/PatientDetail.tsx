import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useParams } from 'react-router'
import { api, ApiError, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import PatientBanner from '../PatientBanner'
import { Button, Card, ErrorNote, Field, Input, Select, Skeleton } from '../ui'
import AdmitCard from './AdmitCard'
import PatientForm from './PatientForm'
import PortalAccessCard from './PortalAccessCard'
import { Allergies, Booking, Consents, Documents, Visits } from './PatientSections'

export default function PatientDetail() {
  const { id } = useParams()
  const { can } = useAuth()
  const [editing, setEditing] = useState(false)
  const patient = useQuery({
    queryKey: ['patient', id],
    queryFn: () => api<Schemas['PatientView']>(`/patients/${id}`),
    retry: (n, e) => !(e instanceof ApiError && e.status < 500) && n < 1,
  })

  if (patient.error instanceof ApiError && patient.error.code === 'BREAK_GLASS_REQUIRED') return <BreakGlass id={id!} />
  if (patient.isLoading) return <Skeleton />
  if (!patient.data) return <ErrorNote error={patient.error} />
  const p = patient.data

  return (
    <>
      <PatientBanner patient={p} />
      <div className="grid gap-6 lg:grid-cols-2">
        {editing ? (
          <div className="lg:col-span-2"><PatientForm patient={p} onCancel={() => setEditing(false)} onSaved={() => setEditing(false)} /></div>
        ) : (
          <Card title="Details" actions={can('patient.update') && <Button variant="secondary" onClick={() => setEditing(true)}>Correct details</Button>}>
            <dl className="grid grid-cols-[9rem_1fr] gap-y-2 text-sm">
              <dt className="text-slate-500">Mobile</dt><dd>{p.phone ?? '—'}</dd>
              <dt className="text-slate-500">E-mail</dt><dd>{p.email ?? '—'}</dd>
              <dt className="text-slate-500">Address</dt>
              <dd>{[p.address?.line, p.address?.city, p.address?.state, p.address?.pincode].filter(Boolean).join(', ') || '—'}</dd>
              <dt className="text-slate-500">Identifiers</dt>
              <dd>{p.identifiers?.map((i) => `${i.type?.replaceAll('_', ' ')}: ${i.maskedValue}`).join(' · ') || '—'}</dd>
              <dt className="text-slate-500">Emergency contact</dt>
              <dd>{p.emergencyContacts?.map((c) => `${c.name} (${c.relationship}) ${c.phone}`).join(' · ') || '—'}</dd>
              <dt className="text-slate-500">Insurance</dt>
              <dd>{p.insurance?.map((i) => `${i.scheme} · ${i.payerName} · ${i.policyNumberMasked}`).join(' · ') || '—'}</dd>
            </dl>
          </Card>
        )}
        {can('appointment.manage') && <Booking patient={p} />}
        {can('admission.manage') && <AdmitCard patientId={p.id!} />}
        <Allergies patient={p} />
        <Consents patient={p} />
        {(can('portal.invite') || can('integration.export')) && <PortalAccessCard patientId={p.id!} />}
        {can('document.read') && <Documents patientId={p.id!} />}
        {can('encounter.read') && <Visits patientId={p.id!} />}
      </div>
    </>
  )
}

/** Restricted record: the user must state why they need access; the access is time-boxed and reviewed. */
function BreakGlass({ id }: { id: string }) {
  const qc = useQueryClient()
  const [reasonCode, setReasonCode] = useState('EMERGENCY_CARE')
  const [reason, setReason] = useState('')
  const open = useMutation({
    mutationFn: () => api(`/patients/${id}/break-glass`, { method: 'POST', body: { reasonCode, reason } }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['patient', id] }),
  })
  return (
    <Card title="Restricted record">
      <p className="mb-4 text-slate-700">
        This record is restricted. Emergency access lasts 60 minutes, is logged with your name and reason, and is reviewed by the privacy officer.
      </p>
      <form className="space-y-4" onSubmit={(e) => { e.preventDefault(); open.mutate() }}>
        <Field label="Reason">
          <Select value={reasonCode} onChange={(e) => setReasonCode(e.target.value)}>
            <option value="EMERGENCY_CARE">Emergency care</option>
            <option value="CONTINUITY_OF_CARE">Continuity of care</option>
            <option value="PATIENT_REQUEST">Patient request</option>
            <option value="OTHER">Other</option>
          </Select>
        </Field>
        <Field label="Details (at least 10 characters)"><Input value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
        <ErrorNote error={open.error} />
        <Button type="submit" variant="danger" disabled={reason.trim().length < 10 || open.isPending}>Open with emergency access</Button>
      </form>
    </Card>
  )
}
