import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { HOSPITAL_TZ, inr, todayISO, useStores } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Table } from '../ui'
import SupplierReturnCard from './SupplierReturnCard'

type Line = { itemId: string; quantity: string; unitPrice: string; batchNo: string; expiryDate: string; mrp: string }
const blank: Line = { itemId: '', quantity: '', unitPrice: '', batchNo: '', expiryDate: '', mrp: '' }

/** Purchase orders and goods receipt (GRN) for one store. */
export default function Purchasing() {
  const { can } = useAuth()
  const qc = useQueryClient()
  const stores = useStores()
  const [picked, setPicked] = useState('')
  const storeId = picked || stores.data?.[0]?.id
  const items = useQuery({ queryKey: ['items'], queryFn: () => api<Schemas['ItemView'][]>('/inventory/items') })
  const suppliers = useQuery({ queryKey: ['suppliers'], queryFn: () => api<Schemas['SupplierView'][]>('/inventory/suppliers') })
  const orders = useQuery({ queryKey: ['pos', storeId], enabled: !!storeId, queryFn: () => api<Schemas['PoView'][]>(`/inventory/purchase-orders?storeId=${storeId}`) })
  const grns = useQuery({ queryKey: ['grns', storeId], enabled: !!storeId, queryFn: () => api<Schemas['GrnView'][]>(`/inventory/grns?storeId=${storeId}`) })
  const name = Object.fromEntries((items.data ?? []).map((i) => [i.id, i.name]))
  const supplierName = Object.fromEntries((suppliers.data ?? []).map((s) => [s.id, s.name]))
  const refresh = () => ['pos', 'grns', 'stock', 'alerts'].forEach((k) => qc.invalidateQueries({ queryKey: [k] }))

  const [mode, setMode] = useState<'PO' | 'GRN'>('PO')
  const [supplierId, setSupplierId] = useState('')
  const [poId, setPoId] = useState('')
  const [invoice, setInvoice] = useState('')
  const [lines, setLines] = useState<Line[]>([{ ...blank }])
  const set = (i: number, patch: Partial<Line>) => setLines(lines.map((l, n) => (n === i ? { ...l, ...patch } : l)))
  const reset = () => { setLines([{ ...blank }]); setInvoice(''); setPoId('') }

  const createPo = useMutation({
    mutationFn: () => api('/inventory/purchase-orders', { method: 'POST', body: {
      supplierId, storeId, lines: lines.filter((l) => l.itemId).map((l) => ({ itemId: l.itemId, quantity: Number(l.quantity), unitPrice: Number(l.unitPrice) })) } }),
    onSuccess: () => { reset(); refresh() },
  })
  const poAction = useMutation({ mutationFn: ({ id, action }: { id: string; action: string }) => api(`/inventory/purchase-orders/${id}/${action}`, { method: 'POST' }), onSuccess: refresh })
  const receive = useMutation({
    mutationFn: () => api('/inventory/grns', { method: 'POST', body: {
      purchaseOrderId: poId || null, supplierId, storeId, invoiceNumber: invoice,
      lines: lines.filter((l) => l.itemId).map((l) => ({ itemId: l.itemId, batchNo: l.batchNo, expiryDate: l.expiryDate,
        quantity: Number(l.quantity), purchasePrice: Number(l.unitPrice), mrp: Number(l.mrp) })) } }),
    onSuccess: () => { reset(); refresh() },
  })
  const startGrnFrom = (po: Schemas['PoView']) => {
    setMode('GRN'); setPoId(po.id!); setSupplierId(po.supplierId!)
    setLines((po.lines ?? []).filter((l) => (l.received ?? 0) < (l.quantity ?? 0))
      .map((l) => ({ ...blank, itemId: l.itemId!, quantity: String((l.quantity ?? 0) - (l.received ?? 0)), unitPrice: String(l.unitPrice) })))
  }
  const tone = { DRAFT: 'slate', ORDERED: 'amber', PARTIALLY_RECEIVED: 'amber', RECEIVED: 'green', CANCELLED: 'red' } as const

  return (
    <>
      <PageTitle>Purchasing</PageTitle>
      <div className="space-y-6">
        <Field label="Store"><Select value={storeId} onChange={(e) => setPicked(e.target.value)}>
          {stores.data?.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
        </Select></Field>

        <Card title={mode === 'PO' ? 'New purchase order' : poId ? 'Receive against purchase order' : 'Receive goods (GRN)'}
              actions={<div className="flex gap-2">
                {can('purchase.manage') && <Button variant={mode === 'PO' ? 'primary' : 'secondary'} onClick={() => { setMode('PO'); reset() }}>Purchase order</Button>}
                {can('grn.receive') && <Button variant={mode === 'GRN' ? 'primary' : 'secondary'} onClick={() => { setMode('GRN'); reset() }}>Direct GRN</Button>}
              </div>}>
          <div className="mb-3 grid gap-3 sm:grid-cols-2">
            <Field label="Supplier"><Select value={supplierId} disabled={!!poId} onChange={(e) => setSupplierId(e.target.value)}>
              <option value="">Choose…</option>{suppliers.data?.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
            </Select></Field>
            {mode === 'GRN' && <Field label="Supplier invoice no."><Input value={invoice} onChange={(e) => setInvoice(e.target.value)} /></Field>}
          </div>
          <div className="space-y-2">
            {lines.map((l, i) => (
              <div key={i} className={`grid gap-2 rounded-lg bg-slate-50 p-2 ${mode === 'GRN' ? 'sm:grid-cols-6' : 'sm:grid-cols-3'}`}>
                <Select value={l.itemId} disabled={!!poId} onChange={(e) => set(i, { itemId: e.target.value })} aria-label={`Item ${i + 1}`}>
                  <option value="">Item…</option>{items.data?.map((it) => <option key={it.id} value={it.id}>{it.name}</option>)}
                </Select>
                <Input inputMode="numeric" placeholder="Qty" value={l.quantity} onChange={(e) => set(i, { quantity: e.target.value })} aria-label={`Quantity ${i + 1}`} />
                <Input inputMode="decimal" placeholder="Unit cost ₹" value={l.unitPrice} onChange={(e) => set(i, { unitPrice: e.target.value })} aria-label={`Unit cost ${i + 1}`} />
                {mode === 'GRN' && <>
                  <Input placeholder="Batch no." value={l.batchNo} onChange={(e) => set(i, { batchNo: e.target.value })} aria-label={`Batch ${i + 1}`} />
                  <Input type="date" min={todayISO()} value={l.expiryDate} onChange={(e) => set(i, { expiryDate: e.target.value })} aria-label={`Expiry ${i + 1}`} />
                  <Input inputMode="decimal" placeholder="MRP ₹ (incl. GST)" value={l.mrp} onChange={(e) => set(i, { mrp: e.target.value })} aria-label={`MRP ${i + 1}`} />
                </>}
              </div>
            ))}
            {!poId && <Button variant="secondary" onClick={() => setLines([...lines, { ...blank }])}>Add line</Button>}
          </div>
          <div className="mt-3"><ErrorNote error={createPo.error ?? receive.error ?? poAction.error} /></div>
          <Button className="mt-3" disabled={!supplierId || (mode === 'GRN' && !invoice.trim()) || createPo.isPending || receive.isPending}
                  onClick={() => (mode === 'PO' ? createPo.mutate() : receive.mutate())}>
            {mode === 'PO' ? 'Save draft order' : 'Receive into stock'}
          </Button>
        </Card>

        <Card title="Purchase orders">
          <Table head={['PO', 'Supplier', 'Lines', 'Value', 'Status', '']} empty={orders.data?.length === 0}>
            {orders.data?.map((po) => (
              <tr key={po.id}>
                <td className="font-mono">{po.poNumber ?? 'Draft'}</td><td>{supplierName[po.supplierId!]}</td>
                <td className="text-sm">{po.lines?.map((l) => `${name[l.itemId!] ?? 'Item'} ${l.received}/${l.quantity}`).join(', ')}</td>
                <td>{inr(po.value)}</td><td><Badge tone={tone[po.status!]}>{po.status?.replace('_', ' ')}</Badge></td>
                <td className="space-x-2 text-right whitespace-nowrap">
                  {can('purchase.manage') && po.status === 'DRAFT' && <Button onClick={() => poAction.mutate({ id: po.id!, action: 'order' })}>Place order</Button>}
                  {can('grn.receive') && (po.status === 'ORDERED' || po.status === 'PARTIALLY_RECEIVED') && <Button onClick={() => startGrnFrom(po)}>Receive</Button>}
                  {can('purchase.manage') && (po.status === 'DRAFT' || po.status === 'ORDERED') &&
                    <Button variant="danger" onClick={() => confirm('Cancel this purchase order?') && poAction.mutate({ id: po.id!, action: 'cancel' })}>Cancel</Button>}
                </td>
              </tr>
            ))}
          </Table>
        </Card>

        {can('purchase.manage') && storeId && <SupplierReturnCard key={storeId} storeId={storeId} />}

        <Card title="Goods received">
          <Table head={['GRN', 'Supplier', 'Invoice', 'Received', 'By']} empty={grns.data?.length === 0}>
            {grns.data?.map((g) => (
              <tr key={g.id}><td className="font-mono">{g.grnNumber}</td><td>{supplierName[g.supplierId!]}</td><td>{g.invoiceNumber}</td>
                <td>{new Date(g.receivedAt!).toLocaleString('en-IN', { timeZone: HOSPITAL_TZ })}</td><td>{g.receivedByName}</td></tr>
            ))}
          </Table>
        </Card>
      </div>
    </>
  )
}
