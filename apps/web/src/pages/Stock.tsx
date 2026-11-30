import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { daysUntil, HOSPITAL_TZ, inr, useStores } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

const alertLabel = { EXPIRED: 'Expired, still on shelf', EXPIRING: 'Expiring within 90 days', LOW_STOCK: 'At or below reorder level' } as const

/** Stock on hand by batch, alerts, movement ledger, wastage, transfers and the controlled-drug register for one store. */
export default function Stock() {
  const { can } = useAuth()
  const qc = useQueryClient()
  const stores = useStores()
  const [picked, setPicked] = useState('')
  const [tab, setTab] = useState<'stock' | 'ledger' | 'controlled'>('stock')
  const storeId = picked || stores.data?.[0]?.id
  const stock = useQuery({ queryKey: ['stock', storeId], enabled: !!storeId, queryFn: () => api<Schemas['StockLine'][]>(`/inventory/stores/${storeId}/stock`) })
  const alerts = useQuery({ queryKey: ['alerts', storeId], enabled: !!storeId, queryFn: () => api<Schemas['Alert'][]>(`/inventory/stores/${storeId}/alerts`) })
  const ledger = useQuery({ queryKey: ['ledger', storeId], enabled: !!storeId && tab === 'ledger', queryFn: () => api<Schemas['LedgerEntry'][]>(`/inventory/stores/${storeId}/ledger`) })
  const register = useQuery({
    queryKey: ['register', storeId], enabled: !!storeId && tab === 'controlled',
    queryFn: () => api<Schemas['RegisterEntry'][]>(`/pharmacy/stores/${storeId}/controlled-register`),
  })
  const refresh = () => ['stock', 'alerts', 'ledger', 'register'].forEach((k) => qc.invalidateQueries({ queryKey: [k] }))
  const waste = useMutation({ mutationFn: (body: unknown) => api('/inventory/wastage', { method: 'POST', body }), onSuccess: refresh })
  const transfer = useMutation({ mutationFn: (body: unknown) => api('/inventory/transfers', { method: 'POST', body }), onSuccess: refresh })
  const [move, setMove] = useState({ itemId: '', toStoreId: '', quantity: '' })

  const writeOff = (b: Schemas['BatchStock'], item: Schemas['StockLine']) => {
    const qty = Number(prompt(`Write off how many of ${item.name} batch ${b.batchNo}? (max ${b.quantity})`))
    if (!(qty > 0)) return
    const reason = daysUntil(b.expiryDate) < 0 ? 'EXPIRED' : (prompt('Reason: DAMAGED, LOST or RECALLED?', 'DAMAGED') ?? '').toUpperCase()
    if (!['EXPIRED', 'DAMAGED', 'LOST', 'RECALLED'].includes(reason)) return
    const witness = item.schedule === 'NDPS' || item.schedule === 'X'
      ? { username: prompt('Controlled drug. Witness username?') ?? '', password: prompt('Witness password?') ?? '' } : null
    waste.mutate({ storeId, batchId: b.batchId, quantity: qty, reason, note: null, witness })
  }

  return (
    <>
      <PageTitle>Stock</PageTitle>
      <div className="space-y-6">
        <div className="flex flex-wrap items-end gap-3">
          <Field label="Store"><Select value={storeId} onChange={(e) => setPicked(e.target.value)}>
            {stores.data?.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
          </Select></Field>
          {(['stock', 'ledger', ...(can('controlled.read') ? ['controlled'] : [])] as const).map((t) => (
            <Button key={t} variant={tab === t ? 'primary' : 'secondary'} onClick={() => setTab(t as typeof tab)}>
              {t === 'stock' ? 'On hand' : t === 'ledger' ? 'Movements' : 'Controlled register'}
            </Button>
          ))}
        </div>

        {!!alerts.data?.length && (
          <Card title={`Alerts (${alerts.data.length})`}>
            <ul className="space-y-1 text-sm">
              {alerts.data.map((a, i) => (
                <li key={i}><Badge tone={a.kind === 'EXPIRED' ? 'red' : 'amber'}>{alertLabel[a.kind as keyof typeof alertLabel]}</Badge>{' '}
                  {a.itemName}{a.batchNo && ` · batch ${a.batchNo} · ${a.expiryDate}`} · qty {a.quantity}{a.kind === 'LOW_STOCK' && ` (reorder at ${a.reorderLevel})`}</li>
              ))}
            </ul>
          </Card>
        )}
        <ErrorNote error={stock.error ?? waste.error ?? transfer.error} />

        {tab === 'stock' && (stock.isLoading ? <Skeleton /> : (
          <Card>
            <Table head={['Item', 'Total', 'Batches (expiry · qty · MRP)']} empty={stock.data?.length === 0}>
              {stock.data?.map((s) => (
                <tr key={s.itemId}>
                  <td>{s.name} {(s.schedule === 'NDPS' || s.schedule === 'X') && <Badge tone="red">controlled</Badge>}
                    <div className="text-sm text-slate-500">{s.genericName} · {s.code}</div></td>
                  <td className={`font-semibold tabular-nums ${(s.total ?? 0) <= (s.reorderLevel ?? 0) ? 'text-red-700' : ''}`}>{s.total} {s.unit}{(s.total ?? 0) <= (s.reorderLevel ?? 0) && ' · low'}</td>
                  <td><div className="flex flex-wrap gap-2">{s.batches?.map((b) => {
                    const d = daysUntil(b.expiryDate)
                    return (
                      <span key={b.batchId} className={`rounded-md px-2 py-1 text-sm ring-1 ${d < 0 ? 'bg-red-50 ring-red-300' : d <= 90 ? 'bg-amber-50 ring-amber-300' : 'ring-slate-200'}`}>
                        {b.batchNo} · {b.expiryDate} · {b.quantity} · {inr(b.mrp)}{d < 0 ? ' · expired' : d <= 90 ? ' · expiring' : ''}
                        {can('stock.wastage') && <button className="ml-2 min-h-11 text-red-700 underline" onClick={() => writeOff(b, s)}>write off</button>}
                      </span>
                    )
                  })}</div></td>
                </tr>
              ))}
            </Table>
          </Card>
        ))}

        {tab === 'stock' && can('stock.transfer') && (
          <Card title="Transfer to another store">
            <form className="grid gap-3 sm:grid-cols-[1fr_1fr_8rem_auto]" onSubmit={(e) => {
              e.preventDefault()
              transfer.mutate({ fromStoreId: storeId, toStoreId: move.toStoreId, lines: [{ itemId: move.itemId, quantity: Number(move.quantity) }] })
              setMove({ ...move, quantity: '' })
            }}>
              <Select value={move.itemId} onChange={(e) => setMove({ ...move, itemId: e.target.value })} aria-label="Item to transfer">
                <option value="">Item…</option>
                {stock.data?.filter((s) => (s.total ?? 0) > 0).map((s) => <option key={s.itemId} value={s.itemId}>{s.name} ({s.total})</option>)}
              </Select>
              <Select value={move.toStoreId} onChange={(e) => setMove({ ...move, toStoreId: e.target.value })} aria-label="Destination store">
                <option value="">To store…</option>
                {stores.data?.filter((s) => s.id !== storeId).map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
              </Select>
              <Input inputMode="numeric" placeholder="Qty" value={move.quantity} onChange={(e) => setMove({ ...move, quantity: e.target.value })} />
              <Button type="submit" disabled={!move.itemId || !move.toStoreId || !(Number(move.quantity) > 0) || transfer.isPending}>Transfer (FEFO)</Button>
            </form>
          </Card>
        )}

        {tab === 'ledger' && (
          <Card><ErrorNote error={ledger.error} />
            <Table head={['When', 'Item', 'Batch', 'Movement', 'Qty', 'Balance', 'By']} empty={ledger.data?.length === 0}>
              {ledger.data?.map((l) => (
                <tr key={l.id}>
                  <td className="whitespace-nowrap">{new Date(l.occurredAt!).toLocaleString('en-IN', { timeZone: HOSPITAL_TZ })}</td>
                  <td>{l.itemName}</td><td className="font-mono">{l.batchNo}</td><td>{l.movement}{l.reason && <div className="text-sm text-slate-500">{l.reason}</div>}</td>
                  <td className={`tabular-nums ${(l.quantity ?? 0) < 0 ? 'text-red-700' : 'text-green-700'}`}>{l.quantity}</td>
                  <td className="tabular-nums">{l.balanceAfter}</td><td>{l.actorName}{l.witnessName && <div className="text-sm">witness: {l.witnessName}</div>}</td>
                </tr>
              ))}
            </Table>
          </Card>
        )}

        {tab === 'controlled' && (
          <Card title="Controlled-drug register (NDPS / Schedule X)"><ErrorNote error={register.error} />
            <Table head={['When', 'Drug', 'Batch', 'Movement', 'Qty', 'Balance', 'By', 'Witness']} empty={register.data?.length === 0}>
              {register.data?.map((r, i) => (
                <tr key={i}>
                  <td className="whitespace-nowrap">{new Date(r.occurredAt!).toLocaleString('en-IN', { timeZone: HOSPITAL_TZ })}</td>
                  <td>{r.itemName}</td><td className="font-mono">{r.batchNo}</td><td>{r.movement}</td>
                  <td className="tabular-nums">{r.quantity}</td><td className="tabular-nums font-semibold">{r.balanceAfter}</td>
                  <td>{r.actorName}</td><td>{r.witnessName ?? '—'}</td>
                </tr>
              ))}
            </Table>
          </Card>
        )}
      </div>
    </>
  )
}
