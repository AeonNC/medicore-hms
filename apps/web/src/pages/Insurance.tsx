import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { inr, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, PageTitle, Skeleton, Table } from '../ui'

type C = Schemas['ClaimView']

const words: Record<string, string> = {
  DRAFT: 'Draft', PREAUTH_REQUESTED: 'Waiting for pre-approval', PREAUTH_APPROVED: 'Pre-approved', PREAUTH_REJECTED: 'Pre-approval refused',
  SUBMITTED: 'Waiting for decision', APPROVED: 'Approved, not paid', REJECTED: 'Rejected', SETTLED: 'Paid',
}
const tone = (s?: string) => (s === 'SETTLED' ? 'green' : s?.endsWith('REJECTED') ? 'red' : s === 'DRAFT' ? 'slate' : 'amber')

/** Insurance claims. Each row offers only the next step. Nothing is sent to the insurer from here. */
export default function Insurance() {
  const { can } = useAuth()
  const qc = useQueryClient()
  const facilityId = useFacilityId()
  const claims = useQuery({ queryKey: ['claims', facilityId], enabled: !!facilityId, queryFn: () => api<C[]>(`/insurance/claims?facilityId=${facilityId}`) })
  const act = useMutation({
    mutationFn: ({ id, step, body }: { id: string; step: string; body: unknown }) => api<C>(`/insurance/claims/${id}/${step}`, { method: 'POST', body }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['claims'] }),
  })
  const ask = (message: string) => prompt(message)?.trim()

  const preauth = (c: C) => {
    const amount = ask('Estimated amount to ask pre-approval for, in ₹')
    if (amount) act.mutate({ id: c.id!, step: 'preauth', body: { amount: Number(amount) } })
  }
  const preauthAnswer = (c: C) => {
    const amount = ask('Amount the insurer pre-approved, in ₹ (0 if refused)')
    if (amount != null && amount !== '') act.mutate({ id: c.id!, step: 'preauth-decision', body: { amount: Number(amount), reference: ask('Insurer reference (optional)') || null } })
  }
  const submit = async (c: C) => {
    const bills = (await api<Schemas['BillView'][]>(`/bills?patientId=${c.patient?.id}`)).filter((b) => b.status === 'FINAL' && (b.balance ?? 0) > 0)
    if (!bills.length) return alert('This patient has no finalised bill with money still due.')
    if (confirm(`Claim ${bills.map((b) => `${b.billNumber} (${inr(b.balance)})`).join(', ')}?`)) {
      act.mutate({ id: c.id!, step: 'submit', body: { billIds: bills.map((b) => b.id) } })
    }
  }
  const decide = (c: C) => {
    const approvedAmount = ask(`Amount the insurer approved of ${inr(c.claimedAmount)}, in ₹ (0 if rejected)`)
    if (approvedAmount != null && approvedAmount !== '') act.mutate({ id: c.id!, step: 'decision', body: { approvedAmount: Number(approvedAmount), note: ask('Note (optional)') || null } })
  }
  const settle = (c: C) => {
    const reference = ask(`Bank reference of the insurer's payment of ${inr(c.approvedAmount)}`)
    if (reference) act.mutate({ id: c.id!, step: 'settle', body: { reference } })
  }

  return (
    <>
      <PageTitle>Insurance claims</PageTitle>
      <Card>
        <ErrorNote error={claims.error ?? act.error} />
        {claims.isLoading ? <Skeleton /> : (
          <Table head={['Claim', 'Patient', 'Insurer', 'Bills', 'Claimed', 'Approved', 'Status', '']} empty={claims.data?.length === 0}>
            {claims.data?.map((c) => (
              <tr key={c.id}>
                <td className="font-mono">{c.claimNumber}</td>
                <td>{c.patient?.name} <span className="font-mono text-sm text-slate-500">{c.patient?.mrn}</span></td>
                <td>{c.insurerName}{c.preauthApproved != null && <div className="text-sm text-slate-500">Pre-approved {inr(c.preauthApproved)}</div>}</td>
                <td>{c.bills?.map((b) => <Link key={b.billId} className="block text-brand-700 underline" to={`/bills/${b.billId}`}>{b.billNumber}</Link>)}</td>
                <td>{c.claimedAmount != null ? inr(c.claimedAmount) : '—'}</td>
                <td>{c.approvedAmount != null ? inr(c.approvedAmount) : '—'}</td>
                <td><Badge tone={tone(c.status)}>{words[c.status!]}</Badge></td>
                <td className="space-x-2 text-right">
                  {c.status === 'APPROVED' && can('insurance.settle') && <Button onClick={() => settle(c)}>Record payment</Button>}
                  {can('insurance.manage') && (
                    <>
                      {c.status === 'DRAFT' && <Button variant="secondary" onClick={() => preauth(c)}>Ask pre-approval</Button>}
                      {c.status === 'PREAUTH_REQUESTED' && <Button variant="secondary" onClick={() => preauthAnswer(c)}>Record answer</Button>}
                      {(c.status === 'DRAFT' || c.status === 'PREAUTH_APPROVED') && <Button variant="secondary" onClick={() => submit(c)}>Submit bills</Button>}
                      {c.status === 'SUBMITTED' && <Button variant="secondary" onClick={() => decide(c)}>Record decision</Button>}
                    </>
                  )}
                </td>
              </tr>
            ))}
          </Table>
        )}
        <p className="mt-3 text-sm text-slate-600">Start a claim from the patient's bill or admission.</p>
      </Card>
    </>
  )
}
