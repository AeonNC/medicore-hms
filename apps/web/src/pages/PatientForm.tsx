import { words } from '../words'
import { zodResolver } from '@hookform/resolvers/zod'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useNavigate } from 'react-router'
import { z } from 'zod'
import { api, ApiError, type Schemas } from '../api/client'
import { NOTICE_VERSION, todayISO, useFacilityId } from '../shared'
import { Button, Card, ErrorNote, Field, Input, Select } from '../ui'

const mobile = z.string().regex(/^[6-9]\d{9}$/, '10-digit mobile number')
const optional = (s: z.ZodString) => s.optional().or(z.literal(''))

const schema = z.object({
  givenName: z.string().trim().min(1, 'Required').max(80),
  familyName: z.string().trim().max(80).optional(),
  sex: z.enum(['FEMALE', 'MALE', 'OTHER', 'UNKNOWN']),
  dateOfBirth: z.string().optional(),
  ageYears: z.string().regex(/^\d{0,3}$/, 'Years').optional(),
  phone: optional(mobile),
  email: optional(z.string().email('Invalid e-mail')),
  line: z.string().max(200).optional(),
  city: z.string().max(80).optional(),
  state: z.string().max(80).optional(),
  pincode: optional(z.string().regex(/^[1-9]\d{5}$/, '6-digit PIN')),
  abha: optional(z.string().regex(/^\d{2}-?\d{4}-?\d{4}-?\d{4}$/, '14-digit ABHA number')),
  aadhaarLast4: optional(z.string().regex(/^\d{4}$/, 'Last 4 digits only')),
  contactName: z.string().max(120).optional(),
  contactRelationship: z.string().max(40).optional(),
  contactPhone: optional(mobile),
  scheme: z.string().optional(),
  payerName: z.string().max(120).optional(),
  policyNumber: z.string().max(64).optional(),
  restricted: z.boolean(),
  noticeGiven: z.boolean(),
}).refine((v) => !!v.dateOfBirth || !!v.ageYears, { path: ['ageYears'], message: 'Date of birth or age is required' })
  .refine((v) => !v.contactName || !!v.contactPhone, { path: ['contactPhone'], message: 'Phone for the emergency contact' })
  .refine((v) => !v.payerName?.trim() === !v.policyNumber?.trim(), { path: ['policyNumber'], message: 'Give both the insurer and the policy number' })

type Values = z.infer<typeof schema>

/** Registration (no `patient`) or correction of demographics (with `patient`). */
export default function PatientForm({ patient, onCancel, onSaved }: { patient?: Schemas['PatientView']; onCancel: () => void; onSaved?: () => void }) {
  const facilityId = useFacilityId()
  const navigate = useNavigate()
  const qc = useQueryClient()
  const [duplicates, setDuplicates] = useState<Schemas['PatientSummary'][]>()
  const form = useForm<Values>({
    resolver: zodResolver(schema),
    defaultValues: patient ? {
      givenName: patient.givenName, familyName: patient.familyName ?? '', sex: patient.sex, phone: patient.phone ?? '',
      email: patient.email ?? '', dateOfBirth: patient.dobEstimated ? '' : patient.dateOfBirth,
      ageYears: patient.dobEstimated ? String(patient.ageYears ?? '') : '', line: patient.address?.line ?? '',
      city: patient.address?.city ?? '', state: patient.address?.state ?? '', pincode: patient.address?.pincode ?? '',
      restricted: !!patient.restricted, noticeGiven: true,
    } : { sex: 'FEMALE', restricted: false, noticeGiven: false },
  })

  const save = useMutation({
    mutationFn: async ({ v, confirm }: { v: Values; confirm: boolean }) => {
      const body = {
        givenName: v.givenName, familyName: v.familyName || null, sex: v.sex,
        dateOfBirth: v.dateOfBirth || null, ageYears: v.dateOfBirth ? null : Number(v.ageYears),
        phone: v.phone || null, email: v.email || null,
        address: { line: v.line || null, city: v.city || null, state: v.state || null, pincode: v.pincode || null },
        restricted: v.restricted,
        ...(patient ? { version: patient.version } : {
          facilityId, noticeVersion: NOTICE_VERSION, confirmNotDuplicate: confirm,
          identifiers: [
            ...(v.abha ? [{ type: 'ABHA_NUMBER', value: v.abha }] : []),
            ...(v.aadhaarLast4 ? [{ type: 'AADHAAR_LAST4', value: v.aadhaarLast4 }] : []),
          ],
          emergencyContacts: v.contactName ? [{ name: v.contactName, relationship: v.contactRelationship || 'Relative', phone: v.contactPhone }] : [],
          insurance: v.payerName?.trim() ? [{ scheme: v.scheme || 'PRIVATE', payerName: v.payerName.trim(), policyNumber: v.policyNumber!.trim() }] : [],
        }),
      }
      return patient
        ? api<Schemas['PatientView']>(`/patients/${patient.id}`, { method: 'PUT', body })
        : api<Schemas['PatientView']>('/patients', { method: 'POST', body })
    },
    onSuccess: (p) => {
      qc.setQueryData(['patient', p.id], p)
      if (patient) onSaved?.()
      else navigate(`/patients/${p.id}`)
    },
    onError: (e) => {
      if (e instanceof ApiError && e.code === 'POSSIBLE_DUPLICATE') setDuplicates(e.details.candidates as Schemas['PatientSummary'][])
    },
  })

  const submit = (confirm: boolean) => form.handleSubmit((v) => {
    if (!patient && !v.noticeGiven) return form.setError('noticeGiven', { message: 'Explain the privacy notice before registering' })
    save.mutate({ v, confirm })
  })
  const e = form.formState.errors
  const r = form.register

  return (
    <Card title={patient ? 'Correct details' : 'Register patient'}>
      <form onSubmit={submit(false)} className="space-y-5" noValidate>
        <div className="grid gap-4 sm:grid-cols-4">
          <Field label="First name *" error={e.givenName?.message}><Input {...r('givenName')} /></Field>
          <Field label="Last name" error={e.familyName?.message}><Input {...r('familyName')} /></Field>
          <Field label="Sex *"><Select {...r('sex')}>{['FEMALE', 'MALE', 'OTHER', 'UNKNOWN'].map((s) => <option key={s} value={s}>{words(s)}</option>)}</Select></Field>
          <Field label="Mobile" error={e.phone?.message}><Input inputMode="numeric" maxLength={10} {...r('phone')} /></Field>
          <Field label="Date of birth" error={e.dateOfBirth?.message}><Input type="date" max={todayISO()} {...r('dateOfBirth')} /></Field>
          <Field label="…or age (years)" error={e.ageYears?.message}><Input inputMode="numeric" maxLength={3} {...r('ageYears')} /></Field>
          <Field label="E-mail" error={e.email?.message}><Input type="email" {...r('email')} /></Field>
          <Field label="PIN code" error={e.pincode?.message}><Input inputMode="numeric" maxLength={6} {...r('pincode')} /></Field>
          <div className="sm:col-span-2"><Field label="Address"><Input {...r('line')} /></Field></div>
          <Field label="City"><Input {...r('city')} /></Field>
          <Field label="State"><Input {...r('state')} /></Field>
        </div>

        {!patient && (
          <div className="grid gap-4 sm:grid-cols-4">
            <Field label="ABHA number" error={e.abha?.message}><Input inputMode="numeric" {...r('abha')} /></Field>
            <Field label="Aadhaar (last 4 only)" error={e.aadhaarLast4?.message}><Input inputMode="numeric" maxLength={4} {...r('aadhaarLast4')} /></Field>
            <Field label="Emergency contact"><Input {...r('contactName')} /></Field>
            <Field label="Relationship"><Input {...r('contactRelationship')} /></Field>
            <Field label="Contact mobile" error={e.contactPhone?.message}><Input inputMode="numeric" maxLength={10} {...r('contactPhone')} /></Field>
            <Field label="Insurance type"><Select {...r('scheme')}>{['PRIVATE', 'CORPORATE', 'PMJAY', 'CGHS', 'ECHS', 'ESIC', 'STATE_SCHEME'].map((x) => <option key={x} value={x}>{words(x)}</option>)}</Select></Field>
            <Field label="Insurer name"><Input {...r('payerName')} /></Field>
            <Field label="Policy number" error={e.policyNumber?.message}><Input autoComplete="off" {...r('policyNumber')} /></Field>
          </div>
        )}

        <div className="space-y-2">
          <label className="flex items-center gap-2"><input type="checkbox" className="size-5" {...r('restricted')} /> Restricted record (sensitive; staff need break-glass to open)</label>
          {!patient && (
            <label className="flex items-center gap-2">
              <input type="checkbox" className="size-5" {...r('noticeGiven')} />
              Privacy notice {NOTICE_VERSION} explained to the patient (purpose: treatment and hospital administration)
            </label>
          )}
          {e.noticeGiven && <p className="text-sm text-red-700">{e.noticeGiven.message}</p>}
        </div>

        {duplicates ? (
          <div className="rounded-lg bg-amber-50 p-4 ring-1 ring-amber-200">
            <p className="font-medium">Possible duplicate: same mobile number and a similar name.</p>
            <ul className="my-2 list-disc pl-6">
              {duplicates.map((d) => <li key={d.id}><Link className="text-brand-700 underline" to={`/patients/${d.id}`}>{d.mrn} · {d.name}</Link></li>)}
            </ul>
            <Button type="button" variant="secondary" onClick={submit(true)}>Not the same person, register anyway</Button>
          </div>
        ) : <ErrorNote error={save.error} />}

        <div className="flex gap-3">
          <Button type="submit" disabled={save.isPending}>{patient ? 'Save' : 'Register'}</Button>
          <Button type="button" variant="secondary" onClick={onCancel}>Cancel</Button>
        </div>
      </form>
    </Card>
  )
}
