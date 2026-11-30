import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { dateTime, inr } from '../shared'
import { Button, Card, ErrorNote, Field, Input, Select, Table } from '../ui'

const blank = { supplierId: '', batchId: '', quantity: '', reason: '', witnessName: '', witnessPassword: '' }

/** Sends one batch back to its supplier. Controlled drugs also need a witness. */
export default function SupplierReturnCard({ storeId }: { storeId: string }) {
  const qc = useQueryClient()
  const suppliers = useQuery({ queryKey: ['suppliers'], queryFn: () => api<Schemas['SupplierView'][]>('/inventory/suppliers') })
  const stock = useQuery({ queryKey: ['stock', storeId], queryFn: () => api<Schemas['StockLine'][]>(`/inventory/stores/${storeId}/stock`) })
  const returns = useQuery({ queryKey: ['supplier-returns', storeId], queryFn: () => api<Schemas['SupplierReturnView'][]>(`/inventory/supplier-returns?storeId=${storeId}`) })
  const [form, setForm] = useState(blank)
  const batches = (stock.data ?? []).flatMap((s) => (s.batches ?? []).filter((b) => (b.quantity ?? 0) > 0)
    .map((b) => ({ ...b, label: `${s.name} · ${b.batchNo} (${b.quantity} left)`, controlled: s.schedule === 'NDPS' || s.schedule === 'X' })))
  const controlled = batches.find((b) => b.batchId === form.batchId)?.controlled
  const send = useMutation({
    mutationFn: () => api('/inventory/supplier-returns', { method: 'POST', body: {
      supplierId: form.supplierId, storeId, reason: form.reason, lines: [{ batchId: form.batchId, quantity: Number(form.quantity) }],
      witness: controlled ? { username: form.witnessName, password: form.witnessPassword } : null } }),
    onSuccess: () => { setForm(blank); ['stock', 'alerts', 'supplier-returns'].forEach((k) => qc.invalidateQueries({ queryKey: [k] })) },
    onError: () => setForm((f) => ({ ...f, witnessPassword: '' })),
  })
  const f = (k: keyof typeof blank) => ({ value: form[k], onChange: (e: { target: { value: string } }) => setForm({ ...form, [k]: e.target.value }) })

  return (
    <Card title="Return to supplier">
      <form className="grid gap-3 sm:grid-cols-4" onSubmit={(e) => { e.preventDefault(); send.mutate() }}>
        <Field label="Return to"><Select {...f('supplierId')}>
          <option value="">Choose supplier…</option>
          {suppliers.data?.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
        </Select></Field>
        <Field label="Batch to return"><Select {...f('batchId')}>
          <option value="">Choose batch…</option>
          {batches.map((b) => <option key={b.batchId} value={b.batchId}>{b.label}</option>)}
        </Select></Field>
        <Field label="Return quantity"><Input inputMode="numeric" {...f('quantity')} /></Field>
        <Field label="Why it goes back"><Input {...f('reason')} /></Field>
        {controlled && <Field label="Witness username"><Input autoComplete="off" {...f('witnessName')} /></Field>}
        {controlled && <Field label="Witness password"><Input type="password" autoComplete="off" {...f('witnessPassword')} /></Field>}
        <div className="sm:col-span-4"><ErrorNote error={send.error} /></div>
        <Button type="submit" variant="secondary" disabled={!form.supplierId || !form.batchId || !form.quantity || !form.reason.trim() || send.isPending}>Record return</Button>
      </form>
      {!!returns.data?.length && (
        <div className="mt-4">
          <Table head={['Return', 'Supplier', 'Reason', 'Value', 'When']}>
            {returns.data.map((r) => (
              <tr key={r.id}><td className="font-mono">{r.returnNumber}</td><td>{r.supplierName}</td><td>{r.reason}</td><td>{inr(r.value)}</td><td>{dateTime(r.returnedAt)}</td></tr>
            ))}
          </Table>
        </div>
      )}
    </Card>
  )
}
