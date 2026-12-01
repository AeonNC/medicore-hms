import { words } from '../words'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useParams } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { HOSPITAL_TZ, inr, printSlip } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'
import StartClaim from './StartClaim'

const MODES = ['CASH', 'UPI', 'CARD', 'NET_BANKING']
type B = Schemas['BillView']

export default function BillDetail() {
  const { id } = useParams()
  const { can } = useAuth()
  const qc = useQueryClient()
  const bill = useQuery({ queryKey: ['bill', id], queryFn: () => api<B>(`/bills/${id}`) })
  const tariffs = useQuery({ queryKey: ['tariffs'], queryFn: () => api<Schemas['TariffView'][]>('/tariffs') })
  const act = useMutation({
    mutationFn: ({ path, method = 'POST', body }: { path: string; method?: string; body?: unknown }) => api<B>(`/bills/${id}${path}`, { method, body }),
    onSuccess: (b) => { qc.setQueryData(['bill', id], b); qc.invalidateQueries({ queryKey: ['bills'] }) },
  })
  const packages = useQuery({ queryKey: ['packages'], queryFn: () => api<Schemas['PackageView'][]>('/packages') })
  const [packageId, setPackageId] = useState('')
  const [tariffId, setTariffId] = useState('')
  const [qty, setQty] = useState(1)
  const [mode, setMode] = useState('CASH')
  const [amount, setAmount] = useState('')
  const [reference, setReference] = useState('')
  const [refund, setRefund] = useState({ amount: '', mode: 'CASH', reference: '', reason: '' })

  if (bill.isLoading) return <Skeleton />
  if (!bill.data) return <ErrorNote error={bill.error} />
  const b = bill.data
  const draft = b.status === 'DRAFT'
  const refundable = (b.paid ?? 0) - (b.refunded ?? 0)

  const collect = async () => {
    const paid = await act.mutateAsync({ path: '/payments', body: { amount: Number(amount || b.balance), mode, reference: reference || null } })
    setAmount(''); setReference('')
    printReceipt(paid)
  }

  return (
    <>
      <PageTitle>{b.billNumber ?? 'Draft bill'} · {b.patient?.name}</PageTitle>
      <div className="space-y-6">
        <Card actions={<Badge tone={b.status === 'PAID' ? 'green' : b.status === 'CANCELLED' ? 'red' : 'amber'}>{b.status}</Badge>}>
          <Table head={['Item', 'Qty', 'Rate', 'Discount', 'GST', 'Amount', '']} empty={!b.items?.length}>
            {b.items?.map((i, line) => (
              <tr key={line}>
                <td>{i.description}{i.discountReason && <div className="text-sm text-slate-500">Discount: {i.discountReason}</div>}</td>
                <td>{i.quantity}</td><td>{inr(i.unitPrice)}</td><td>{inr(i.discount)}</td>
                <td>{i.gstRate ? `${i.gstRate}% · ${inr(i.tax)}` : 'exempt'}</td><td className="font-medium">{inr(i.amount)}</td>
                <td className="space-x-2 text-right whitespace-nowrap">
                  {draft && can('billing.discount') && <Button variant="secondary" onClick={() => {
                    const value = prompt(`Discount on "${i.description}" in ₹ (max ${i.unitPrice! * i.quantity!})`)
                    const reason = value && prompt('Reason for the discount?')
                    if (value && reason?.trim()) act.mutate({ path: `/items/${line}/discount`, body: { amount: Number(value), reason } })
                  }}>Discount</Button>}
                  {draft && can('billing.create') && <Button variant="danger" onClick={() => act.mutate({ path: `/items/${line}`, method: 'DELETE' })}>Remove</Button>}
                </td>
              </tr>
            ))}
          </Table>
          <dl className="mt-4 ml-auto grid max-w-xs grid-cols-2 gap-1 text-right">
            <dt>Subtotal</dt><dd>{inr(b.subtotal)}</dd><dt>Discount</dt><dd>−{inr(b.discountTotal)}</dd>
            <dt>GST</dt><dd>{inr(b.taxTotal)}</dd><dt className="font-semibold">Total</dt><dd className="font-semibold">{inr(b.total)}</dd>
            <dt>Paid</dt><dd>{inr(b.paid)}</dd>{!!b.refunded && <><dt>Refunded</dt><dd>−{inr(b.refunded)}</dd></>}<dt className="font-semibold">Balance</dt><dd className="font-semibold">{inr(b.balance)}</dd>
          </dl>
          <ErrorNote error={act.error} />
        </Card>

        {draft && can('billing.create') && (
          <Card title="Add item">
            <form className="grid gap-3 sm:grid-cols-[1fr_6rem_auto]" onSubmit={(e) => { e.preventDefault(); act.mutate({ path: '/items', body: { tariffId, quantity: qty } }) }}>
              <Select required value={tariffId} onChange={(e) => setTariffId(e.target.value)} aria-label="Service">
                <option value="">Choose service…</option>
                {tariffs.data?.map((t) => <option key={t.id} value={t.id}>{t.name} · {inr(t.price)}{t.gstRate ? ` + ${t.gstRate}% GST` : ''}</option>)}
              </Select>
              <Input type="number" min={1} max={999} value={qty} onChange={(e) => setQty(Number(e.target.value))} aria-label="Quantity" />
              <Button type="submit" variant="secondary">Add</Button>
            </form>
            {!!packages.data?.length && (
              <form className="mt-3 flex flex-wrap gap-2" onSubmit={(e) => { e.preventDefault(); act.mutate({ path: '/package', body: { packageId } }) }}>
                <Select required className="max-w-72" aria-label="Package" value={packageId} onChange={(e) => setPackageId(e.target.value)}>
                  <option value="">Choose package…</option>
                  {packages.data.map((p) => <option key={p.id} value={p.id}>{p.name} · {inr(p.price)}</option>)}
                </Select>
                <Button type="submit" variant="secondary">Apply package</Button>
              </form>
            )}
            <Button className="mt-4" disabled={!b.items?.length || act.isPending}
                    onClick={() => confirm(`Finalise for ${inr(b.total)}? The bill gets an invoice number and can no longer be edited.`) && act.mutate({ path: '/finalize' })}>
              Finalise bill
            </Button>
          </Card>
        )}

        {b.status === 'FINAL' && can('insurance.manage') && <StartClaim patientId={b.patient!.id!} />}

        {b.status === 'FINAL' && can('payment.collect') && (
          <Card title="Collect payment">
            <form className="grid gap-3 sm:grid-cols-4 sm:items-end" onSubmit={(e) => { e.preventDefault(); collect() }}>
              <Field label="Mode"><Select value={mode} onChange={(e) => setMode(e.target.value)}>{MODES.map((m) => <option key={m} value={m}>{words(m)}</option>)}</Select></Field>
              <Field label="Amount ₹"><Input inputMode="decimal" placeholder={String(b.balance)} value={amount} onChange={(e) => setAmount(e.target.value)} /></Field>
              {mode !== 'CASH' && <Field label="Reference no."><Input value={reference} onChange={(e) => setReference(e.target.value)} /></Field>}
              <Button type="submit" disabled={act.isPending || (mode !== 'CASH' && !reference.trim())}>Collect &amp; print receipt</Button>
            </form>
          </Card>
        )}

        {!!b.payments?.length && (
          <Card title="Receipts">
            <Table head={['Receipt', 'Mode', 'Amount', 'When', '']}>
              {b.payments.map((p) => (
                <tr key={p.id}>
                  <td className="font-mono">{p.receiptNumber}</td><td>{p.mode}{p.reference && ` · ${p.reference}`}</td><td>{inr(p.amount)}</td>
                  <td>{new Date(p.receivedAt!).toLocaleString('en-IN', { timeZone: HOSPITAL_TZ })}</td>
                  <td className="text-right"><Button variant="secondary" onClick={() => printReceipt(b, p.id)}>Reprint</Button></td>
                </tr>
              ))}
            </Table>
          </Card>
        )}

        {refundable > 0 && can('billing.refund') && (
          <Card title="Refund">
            <form className="grid gap-3 sm:grid-cols-4 sm:items-end" onSubmit={(e) => {
              e.preventDefault()
              if (!confirm(`Give back ${inr(Number(refund.amount))}? This cannot be undone.`)) return
              act.mutateAsync({ path: '/refunds', body: { ...refund, amount: Number(refund.amount), reference: refund.reference || null } })
                .then(() => setRefund({ amount: '', mode: 'CASH', reference: '', reason: '' })).catch(() => undefined)
            }}>
              <Field label="Refund amount ₹"><Input required inputMode="decimal" placeholder={`up to ${refundable}`} value={refund.amount} onChange={(e) => setRefund({ ...refund, amount: e.target.value })} /></Field>
              <Field label="Paid back by"><Select value={refund.mode} onChange={(e) => setRefund({ ...refund, mode: e.target.value })}>{MODES.map((m) => <option key={m} value={m}>{words(m)}</option>)}</Select></Field>
              {refund.mode !== 'CASH' && <Field label="Refund reference no."><Input value={refund.reference} onChange={(e) => setRefund({ ...refund, reference: e.target.value })} /></Field>}
              <Field label="Reason for the refund"><Input required pattern=".*\S.*" value={refund.reason} onChange={(e) => setRefund({ ...refund, reason: e.target.value })} /></Field>
              <Button type="submit" variant="danger" disabled={act.isPending}>Give refund</Button>
            </form>
          </Card>
        )}

        {!!b.refunds?.length && (
          <Card title="Refunds">
            <Table head={['Refund', 'Mode', 'Amount', 'Reason', 'By']}>
              {b.refunds.map((r) => (
                <tr key={r.id}>
                  <td className="font-mono">{r.refundNumber}</td><td>{r.mode}{r.reference && ` · ${r.reference}`}</td><td>{inr(r.amount)}</td>
                  <td>{r.reason}</td><td>{r.refundedBy}, {new Date(r.refundedAt!).toLocaleString('en-IN', { timeZone: HOSPITAL_TZ })}</td>
                </tr>
              ))}
            </Table>
          </Card>
        )}

        {(b.status === 'DRAFT' || b.status === 'FINAL') && !b.paid && can('billing.cancel') && (
          <Button variant="danger" onClick={() => {
            const reason = prompt('Reason for cancelling this bill?')
            if (reason?.trim()) act.mutate({ path: '/cancel', body: { reason } })
          }}>Cancel bill</Button>
        )}
      </div>
    </>
  )
}

/** Receipt for one payment (the latest by default), with the bill lines it pays for. */
function printReceipt(b: B, paymentId?: string) {
  const p = paymentId ? b.payments?.find((x) => x.id === paymentId) : b.payments?.at(-1)
  if (!p) return
  printSlip([
    ['MediCore HMS · Receipt', 'font-weight:700;font-size:16px'],
    [`Receipt ${p.receiptNumber}`], [`Bill ${b.billNumber}`],
    [`${b.patient?.name} · ${b.patient?.mrn}`, 'margin-bottom:8px'],
    ...(b.items ?? []).map((i): [string] => [`${i.description} × ${i.quantity}: ${inr(i.amount)}`]),
    [`Bill total ${inr(b.total)}`, 'margin-top:8px;font-weight:700'],
    [`Received ${inr(p.amount)} by ${p.mode}${p.reference ? ` (${p.reference})` : ''}`],
    [`Balance ${inr(b.balance)}`],
    [new Date(p.receivedAt!).toLocaleString('en-IN', { timeZone: HOSPITAL_TZ }), 'margin-top:12px;font-size:12px'],
  ])
}
