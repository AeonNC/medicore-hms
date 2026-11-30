import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { useParams } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { HOSPITAL_TZ, inr, printSlip } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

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
  const [tariffId, setTariffId] = useState('')
  const [qty, setQty] = useState(1)
  const [mode, setMode] = useState('CASH')
  const [amount, setAmount] = useState('')
  const [reference, setReference] = useState('')

  if (bill.isLoading) return <Skeleton />
  if (!bill.data) return <ErrorNote error={bill.error} />
  const b = bill.data
  const draft = b.status === 'DRAFT'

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
            <dt>Paid</dt><dd>{inr(b.paid)}</dd><dt className="font-semibold">Balance</dt><dd className="font-semibold">{inr(b.balance)}</dd>
          </dl>
          <ErrorNote error={act.error} />
        </Card>

        {draft && can('billing.create') && (
          <Card title="Add item">
            <form className="grid gap-3 sm:grid-cols-[1fr_6rem_auto]" onSubmit={(e) => { e.preventDefault(); act.mutate({ path: '/items', body: { tariffId, quantity: qty } }) }}>
              <Select value={tariffId} onChange={(e) => setTariffId(e.target.value)} aria-label="Service">
                <option value="">Choose service…</option>
                {tariffs.data?.map((t) => <option key={t.id} value={t.id}>{t.name} · {inr(t.price)}{t.gstRate ? ` + ${t.gstRate}% GST` : ''}</option>)}
              </Select>
              <Input type="number" min={1} max={999} value={qty} onChange={(e) => setQty(Number(e.target.value))} aria-label="Quantity" />
              <Button type="submit" variant="secondary" disabled={!tariffId}>Add</Button>
            </form>
            <Button className="mt-4" disabled={!b.items?.length || act.isPending}
                    onClick={() => confirm(`Finalise for ${inr(b.total)}? The bill gets an invoice number and can no longer be edited.`) && act.mutate({ path: '/finalize' })}>
              Finalise bill
            </Button>
          </Card>
        )}

        {b.status === 'FINAL' && can('payment.collect') && (
          <Card title="Collect payment">
            <form className="grid gap-3 sm:grid-cols-4 sm:items-end" onSubmit={(e) => { e.preventDefault(); collect() }}>
              <Field label="Mode"><Select value={mode} onChange={(e) => setMode(e.target.value)}>{MODES.map((m) => <option key={m}>{m}</option>)}</Select></Field>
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
