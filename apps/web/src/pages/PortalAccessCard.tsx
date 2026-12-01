import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, apiRaw, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { dateTime } from '../shared'
import { Badge, Button, Card, ErrorNote } from '../ui'

/** Portal access (give a one-time code after checking identity, or switch off) and the FHIR export of the record. */
export default function PortalAccessCard({ patientId }: { patientId: string }) {
  const { can } = useAuth()
  const qc = useQueryClient()
  const key = ['portal-access', patientId]
  const status = useQuery({
    queryKey: key, enabled: can('portal.invite'),
    queryFn: () => api<Schemas['PortalStatus']>(`/patients/${patientId}/portal`),
  })
  const [issued, setIssued] = useState<Schemas['Invite']>()
  const invite = useMutation({
    mutationFn: () => api<Schemas['Invite']>(`/patients/${patientId}/portal/invite`, { method: 'POST' }),
    onSuccess: (result) => { setIssued(result); void qc.invalidateQueries({ queryKey: key }) },
  })
  const off = useMutation({
    mutationFn: () => api(`/patients/${patientId}/portal/disable`, { method: 'POST' }),
    onSuccess: () => { setIssued(undefined); void qc.invalidateQueries({ queryKey: key }) },
  })
  const download = useMutation({
    mutationFn: async () => {
      const text = await (await apiRaw(`/integrations/fhir/patients/${patientId}`)).text()
      const link = document.createElement('a')
      link.href = URL.createObjectURL(new Blob([text], { type: 'application/fhir+json' }))
      link.download = 'record-fhir.json'
      link.click()
      URL.revokeObjectURL(link.href)
    },
  })
  const s = status.data
  return (
    <Card title="Patient portal and sharing">
      <ErrorNote error={status.error ?? invite.error ?? off.error ?? download.error} />
      {can('portal.invite') && s && (
        <div className="space-y-3">
          <p>
            {s.enabled ? <Badge tone="green">Access on</Badge> : <Badge>No access</Badge>}{' '}
            {s.enabled && (s.hasPassword ? 'Has a password.' : 'Has not signed in yet.')}
            {s.lastSignIn && ` Last signed in ${dateTime(s.lastSignIn)}.`}
          </p>
          {!s.eligible && <p className="text-slate-500">{s.reason}</p>}
          {issued && (
            <p role="status" className="rounded-lg bg-amber-50 p-3 text-amber-900">
              Code for the patient: <b className="font-mono text-xl" data-testid="portal-code">{issued.code}</b>. Valid for 48 hours and shown only now.
              Give it only after you have checked who they are.
            </p>
          )}
          <div className="flex flex-wrap gap-2">
            {s.eligible && <Button onClick={() => invite.mutate()} disabled={invite.isPending}>{s.enabled ? 'Give a new code' : 'Give portal access'}</Button>}
            {s.enabled && <Button variant="danger" onClick={() => confirm('Switch off portal access for this patient?') && off.mutate()}>Switch off access</Button>}
          </div>
        </div>
      )}
      {can('integration.export') && (
        <div className="mt-4">
          <Button variant="secondary" onClick={() => download.mutate()} disabled={download.isPending}>Download record for sharing (FHIR)</Button>
          <p className="mt-1 text-sm text-slate-500">Only with the patient's consent to share through ABDM.</p>
        </div>
      )}
    </Card>
  )
}
