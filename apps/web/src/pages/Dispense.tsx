import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { ageSex, HOSPITAL_TZ, useStores } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

type Choice = { itemId: string; quantity: string; reason: string; include: boolean }

const matches = (prescribed: string, item: Schemas['ItemView']) =>
  [item.genericName, item.name].some((n) => n && (n.toLowerCase().includes(prescribed.toLowerCase()) || prescribed.toLowerCase().includes(n.toLowerCase())))

/** Dispense one prescription from the chosen pharmacy store: pick stock per line, partial quantities allowed. */
export default function Dispense() {
  const { id } = useParams()
  const { can } = useAuth()
  const qc = useQueryClient()
  const stores = useStores('PHARMACY')
  const [storeId, setStoreId] = useState('')
  const store = storeId || stores.data?.[0]?.id
  const rx = useQuery({ queryKey: ['dispense', id], queryFn: () => api<Schemas['PrescriptionForDispense']>(`/pharmacy/prescriptions/${id}`) })
  const stock = useQuery({
    queryKey: ['stock', store],
    enabled: !!store,
    queryFn: () => api<Schemas['StockLine'][]>(`/inventory/stores/${store}/stock`),
  })
  const items = useQuery({ queryKey: ['items'], queryFn: () => api<Schemas['ItemView'][]>('/inventory/items') })
  const [choices, setChoices] = useState<Record<number, Choice>>({})
  const [witness, setWitness] = useState({ username: '', password: '' })

  const refresh = () => {
    qc.invalidateQueries({ queryKey: ['dispense', id] })
    qc.invalidateQueries({ queryKey: ['stock', store] })
    qc.invalidateQueries({ queryKey: ['pharmacy', 'pending'] })
  }
  const dispense = useMutation({
    mutationFn: (body: unknown) => api<Schemas['DispenseView']>('/pharmacy/dispenses', { method: 'POST', body }),
    onSuccess: () => { setChoices({}); setWitness({ username: '', password: '' }); refresh() },
  })
  const giveBack = useMutation({
    mutationFn: ({ dispenseId, line, quantity, reason }: { dispenseId: string; line: number; quantity: number; reason: string }) =>
      api(`/pharmacy/dispenses/${dispenseId}/lines/${line}/return`, { method: 'POST', body: { quantity, reason } }),
    onSuccess: refresh,
  })

  if (rx.isLoading) return <Skeleton />
  if (!rx.data) return <ErrorNote error={rx.error} />
  const { prescription: p, patient, dispensedSoFar = {}, dispenses = [] } = rx.data
  const open = p?.status === 'ACTIVE' || p?.status === 'PARTIALLY_DISPENSED'
  const inStock = Object.fromEntries((stock.data ?? []).map((s) => [s.itemId, s.total ?? 0]))
  const itemById = Object.fromEntries((items.data ?? []).map((i) => [i.id, i]))

  const choice = (line: Schemas['PrescribedLine']): Choice => {
    const remaining = line.expectedQuantity != null ? Math.max(line.expectedQuantity - (dispensedSoFar[line.lineNo!] ?? 0), 0) : ''
    const suggested = items.data?.find((i) => matches(line.drugName!, i) && (inStock[i.id!] ?? 0) > 0)
    return choices[line.lineNo!] ?? { itemId: suggested?.id ?? '', quantity: String(remaining), reason: '', include: remaining !== 0 }
  }
  const set = (line: Schemas['PrescribedLine'], patch: Partial<Choice>) => setChoices({ ...choices, [line.lineNo!]: { ...choice(line), ...patch } })
  const selected = (p?.lines ?? []).filter((l) => choice(l).include && choice(l).itemId && Number(choice(l).quantity) > 0)
  const needsWitness = selected.some((l) => itemById[choice(l).itemId]?.controlled)

  const submit = () => dispense.mutate({
    prescriptionId: id, storeId: store,
    lines: selected.map((l) => ({ prescriptionLine: l.lineNo, itemId: choice(l).itemId, quantity: Number(choice(l).quantity), substitutionReason: choice(l).reason || null })),
    witness: needsWitness ? witness : null,
  })

  return (
    <>
      <PageTitle>Dispense · {patient?.name} <span className="text-base font-normal text-slate-500">{patient && ageSex(patient)} · {patient?.mrn}</span></PageTitle>
      <div className="space-y-6">
        <Card title={`Prescribed by ${p?.prescriberName}`} actions={<Badge tone={open ? 'amber' : 'green'}>{p?.status?.replace('_', ' ').toLowerCase()}</Badge>}>
          {(stores.data?.length ?? 0) > 1 && (
            <Field label="Dispense from"><Select value={store} onChange={(e) => setStoreId(e.target.value)}>
              {stores.data?.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
            </Select></Field>
          )}
          <div className="mt-4 space-y-3">
            {p?.lines?.map((line) => {
              const c = choice(line)
              const item = itemById[c.itemId]
              const substitution = item && !matches(line.drugName!, item)
              return (
                <div key={line.lineNo} className="rounded-lg p-3 ring-1 ring-slate-200">
                  <div className="mb-2 flex flex-wrap items-center gap-2">
                    {open && <input type="checkbox" className="size-5" checked={c.include} onChange={(e) => set(line, { include: e.target.checked })} aria-label={`Dispense ${line.drugName}`} />}
                    <b>{line.drugName} {line.strength}</b>
                    <span className="text-slate-600">{line.dose} {line.frequency} × {line.durationDays} d {line.instructions && `· ${line.instructions}`}</span>
                    <span className="ml-auto text-sm text-slate-600">
                      Given {dispensedSoFar[line.lineNo!] ?? 0}{line.expectedQuantity != null ? ` of ${line.expectedQuantity}` : ''}
                    </span>
                  </div>
                  {open && c.include && (
                    <div className="grid gap-2 sm:grid-cols-[1fr_8rem]">
                      <Select value={c.itemId} onChange={(e) => set(line, { itemId: e.target.value })} aria-label={`Stock item for ${line.drugName}`}>
                        <option value="">Choose stock item…</option>
                        {items.data?.filter((i) => i.kind === 'DRUG').map((i) => (
                          <option key={i.id} value={i.id}>{i.name} — {i.genericName} · in stock {inStock[i.id!] ?? 0}{i.controlled ? ' · CONTROLLED' : ''}</option>
                        ))}
                      </Select>
                      <Input inputMode="numeric" value={c.quantity} onChange={(e) => set(line, { quantity: e.target.value })} aria-label={`Quantity of ${line.drugName}`} />
                      {substitution && (
                        <Input className="sm:col-span-2" placeholder={`Substituting ${item.name} for ${line.drugName}: reason`} value={c.reason}
                               onChange={(e) => set(line, { reason: e.target.value })} />
                      )}
                    </div>
                  )}
                </div>
              )
            })}
          </div>
          {open && needsWitness && (
            <div className="mt-4 grid gap-3 rounded-lg bg-amber-50 p-3 ring-1 ring-amber-200 sm:grid-cols-2">
              <p className="sm:col-span-2 font-medium text-amber-900">Controlled drug: a second pharmacist, nurse or store manager must witness with their own password.</p>
              <Field label="Witness username"><Input autoComplete="off" value={witness.username} onChange={(e) => setWitness({ ...witness, username: e.target.value })} /></Field>
              <Field label="Witness password"><Input type="password" autoComplete="off" value={witness.password} onChange={(e) => setWitness({ ...witness, password: e.target.value })} /></Field>
            </div>
          )}
          <div className="mt-4"><ErrorNote error={dispense.error} /></div>
          {open && can('pharmacy.dispense') && (
            <Button className="mt-4" onClick={submit} disabled={selected.length === 0 || dispense.isPending || (needsWitness && (!witness.username || !witness.password))}>
              Dispense {selected.length} line(s)
            </Button>
          )}
        </Card>

        {dispenses.map((d) => (
          <Card key={d.id} title={d.dispenseNumber} actions={d.billId && can('billing.read') && <Link className="text-brand-700 hover:underline" to={`/bills/${d.billId}`}>Pharmacy bill</Link>}>
            <p className="mb-2 text-sm text-slate-600">
              {d.pharmacistName}{d.witnessName && ` · witnessed by ${d.witnessName}`} · {new Date(d.createdAt!).toLocaleString('en-IN', { timeZone: HOSPITAL_TZ })}
            </p>
            <ErrorNote error={giveBack.error} />
            <Table head={['Item', 'Batch', 'Expiry', 'Qty', 'Returned', '']}>
              {d.lines?.map((l) => (
                <tr key={l.lineNo}>
                  <td>{l.itemName}{l.substitutionReason && <div className="text-xs text-amber-700">Substituted: {l.substitutionReason}</div>}</td>
                  <td className="font-mono">{l.batchNo}</td><td>{l.expiryDate}</td><td>{l.quantity}</td><td>{l.returned}</td>
                  <td className="text-right">{can('pharmacy.return') && (l.returned ?? 0) < (l.quantity ?? 0) && (
                    <Button variant="secondary" onClick={() => {
                      const qty = Number(prompt(`How many of ${l.itemName} are returned? (max ${(l.quantity ?? 0) - (l.returned ?? 0)})`))
                      const reason = qty > 0 && prompt('Reason for the return?')
                      if (qty > 0 && reason) giveBack.mutate({ dispenseId: d.id!, line: l.lineNo!, quantity: qty, reason })
                    }}>Return</Button>
                  )}</td>
                </tr>
              ))}
            </Table>
          </Card>
        ))}
      </div>
    </>
  )
}
