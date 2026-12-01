import { words } from '../words'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

const blank = { code: '', kind: 'DRUG', name: '', genericName: '', form: 'TABLET', strength: '', unit: 'TAB', hsnCode: '', gstRate: '12', schedule: 'NONE', reorderLevel: '0' }
const FORMS = ['TABLET', 'CAPSULE', 'SYRUP', 'INJECTION', 'DROPS', 'OINTMENT', 'INHALER', 'OTHER']
const UNITS = ['TAB', 'CAP', 'ML', 'VIAL', 'AMP', 'BOTTLE', 'TUBE', 'SACHET', 'PIECE', 'BOX']
const SCHEDULES = ['NONE', 'OTC', 'H', 'H1', 'X', 'NDPS']

/** Item master (drugs and consumables) and suppliers. */
export default function Items() {
  const { can } = useAuth()
  const qc = useQueryClient()
  const [q, setQ] = useState('')
  const items = useQuery({ queryKey: ['items'], queryFn: () => api<Schemas['ItemView'][]>('/inventory/items') })
  const suppliers = useQuery({ queryKey: ['suppliers'], queryFn: () => api<Schemas['SupplierView'][]>('/inventory/suppliers') })
  const [form, setForm] = useState(blank)
  const [supplier, setSupplier] = useState({ name: '', gstin: '', phone: '' })
  const create = useMutation({
    mutationFn: () => api('/inventory/items', { method: 'POST', body: {
      ...form, genericName: form.kind === 'DRUG' ? form.genericName : null, form: form.kind === 'DRUG' ? form.form : null,
      hsnCode: form.hsnCode || null, gstRate: Number(form.gstRate), reorderLevel: Number(form.reorderLevel), active: true } }),
    onSuccess: () => { setForm(blank); qc.invalidateQueries({ queryKey: ['items'] }) },
  })
  const addSupplier = useMutation({
    mutationFn: () => api('/inventory/suppliers', { method: 'POST', body: { name: supplier.name, gstin: supplier.gstin || null, phone: supplier.phone || null } }),
    onSuccess: () => { setSupplier({ name: '', gstin: '', phone: '' }); qc.invalidateQueries({ queryKey: ['suppliers'] }) },
  })
  const f = (k: keyof typeof blank) => ({ value: form[k], onChange: (e: { target: { value: string } }) => setForm({ ...form, [k]: e.target.value }) })
  const shown = (items.data ?? []).filter((i) => `${i.name} ${i.genericName ?? ''} ${i.code}`.toLowerCase().includes(q.toLowerCase()))

  return (
    <>
      <PageTitle>Items &amp; suppliers</PageTitle>
      <div className="space-y-6">
        {can('item.manage') && <p className="text-sm text-slate-600">These lists are shared by all facilities, so only hospital-wide staff can change them.</p>}
        {can('item.manage') && (
          <Card title="Add item">
            <form className="grid gap-3 sm:grid-cols-4" onSubmit={(e) => { e.preventDefault(); create.mutate() }}>
              <Field label="Code"><Input required {...f('code')} onChange={(e) => setForm({ ...form, code: e.target.value.toUpperCase() })} /></Field>
              <Field label="Kind"><Select {...f('kind')}><option>DRUG</option><option>CONSUMABLE</option></Select></Field>
              <Field label="Name on pack"><Input required {...f('name')} /></Field>
              {form.kind === 'DRUG' && <Field label="Generic name"><Input {...f('genericName')} /></Field>}
              {form.kind === 'DRUG' && <Field label="Form"><Select {...f('form')}>{FORMS.map((x) => <option key={x} value={x}>{words(x)}</option>)}</Select></Field>}
              <Field label="Strength / size"><Input {...f('strength')} /></Field>
              <Field label="Unit"><Select {...f('unit')}>{UNITS.map((x) => <option key={x} value={x}>{words(x)}</option>)}</Select></Field>
              <Field label="HSN code"><Input inputMode="numeric" {...f('hsnCode')} /></Field>
              <Field label="GST %"><Select {...f('gstRate')}>{['0', '5', '12', '18', '28'].map((x) => <option key={x} value={x}>{words(x)}</option>)}</Select></Field>
              <Field label="Schedule"><Select {...f('schedule')}>{SCHEDULES.map((x) => <option key={x} value={x}>{words(x)}</option>)}</Select></Field>
              <Field label="Reorder level"><Input inputMode="numeric" {...f('reorderLevel')} /></Field>
              <div className="sm:col-span-4"><ErrorNote error={create.error} /></div>
              <Button type="submit" disabled={create.isPending}>Add item</Button>
            </form>
          </Card>
        )}
        <Card title="Items" actions={<Input placeholder="Filter" value={q} onChange={(e) => setQ(e.target.value)} aria-label="Filter items" />}>
          <ErrorNote error={items.error} />
          {items.isLoading ? <Skeleton /> : (
            <Table head={['Code', 'Item', 'Form', 'GST', 'Schedule', 'Reorder']} empty={shown.length === 0}>
              {shown.map((i) => (
                <tr key={i.id}>
                  <td className="font-mono">{i.code}</td>
                  <td>{i.name}<div className="text-sm text-slate-500">{i.genericName ?? i.kind?.toLowerCase()} {i.strength}</div></td>
                  <td>{i.form?.toLowerCase() ?? '—'} · {i.unit}</td><td>{i.gstRate}%</td>
                  <td>{i.controlled ? <Badge tone="red">{i.schedule}</Badge> : <Badge>{i.schedule}</Badge>}</td><td>{i.reorderLevel}</td>
                </tr>
              ))}
            </Table>
          )}
        </Card>
        <Card title="Suppliers">
          <ul className="mb-4 space-y-1">{suppliers.data?.map((s) => <li key={s.id}>{s.name} <span className="text-sm text-slate-500">{s.gstin} {s.phone}</span></li>)}</ul>
          {can('item.manage') && (
            <form className="grid gap-3 sm:grid-cols-[1fr_12rem_10rem_auto]" onSubmit={(e) => { e.preventDefault(); addSupplier.mutate() }}>
              <Input required pattern=".*\S.*" placeholder="Supplier name" value={supplier.name} onChange={(e) => setSupplier({ ...supplier, name: e.target.value })} />
              <Input placeholder="GSTIN" value={supplier.gstin} onChange={(e) => setSupplier({ ...supplier, gstin: e.target.value.toUpperCase() })} />
              <Input placeholder="Phone" value={supplier.phone} onChange={(e) => setSupplier({ ...supplier, phone: e.target.value })} />
              <Button type="submit" variant="secondary">Add supplier</Button>
              <div className="sm:col-span-4"><ErrorNote error={addSupplier.error} /></div>
            </form>
          )}
        </Card>
      </div>
    </>
  )
}
