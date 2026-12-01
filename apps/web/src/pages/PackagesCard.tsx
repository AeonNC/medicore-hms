import { words } from '../words'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { inr } from '../shared'
import { Button, Card, ErrorNote, Field, Input, Select, Table } from '../ui'

const blank = { code: '', name: '', price: '', gstRate: '0' }

/** Fixed-price packages. Each ticked service is covered once. */
export default function PackagesCard() {
  const qc = useQueryClient()
  const packages = useQuery({ queryKey: ['packages'], queryFn: () => api<Schemas['PackageView'][]>('/packages') })
  const tariffs = useQuery({ queryKey: ['tariffs'], queryFn: () => api<Schemas['TariffView'][]>('/tariffs') })
  const [form, setForm] = useState(blank)
  const [covered, setCovered] = useState<string[]>([])
  const create = useMutation({
    mutationFn: () => api('/packages', { method: 'POST', body: { ...form, price: Number(form.price), gstRate: Number(form.gstRate), items: covered.map((tariffId) => ({ tariffId, quantity: 1 })) } }),
    onSuccess: () => { setForm(blank); setCovered([]); qc.invalidateQueries({ queryKey: ['packages'] }) },
  })
  const f = (k: keyof typeof blank) => ({ value: form[k], onChange: (e: { target: { value: string } }) => setForm({ ...form, [k]: e.target.value }) })

  return (
    <Card title="Packages">
      <Table head={['Code', 'Package', 'Price']} empty={packages.data?.length === 0}>
        {packages.data?.map((p) => <tr key={p.id}><td className="font-mono">{p.code}</td><td>{p.name}</td><td>{inr(p.price)}</td></tr>)}
      </Table>
      <form className="mt-4 grid gap-3 sm:grid-cols-4" onSubmit={(e) => { e.preventDefault(); create.mutate() }}>
        <Field label="Package code"><Input required {...f('code')} onChange={(e) => setForm({ ...form, code: e.target.value.toUpperCase() })} /></Field>
        <Field label="Package name"><Input required {...f('name')} /></Field>
        <Field label="Package price ₹"><Input required inputMode="decimal" {...f('price')} /></Field>
        <Field label="Package GST %"><Select {...f('gstRate')}>{['0', '5', '12', '18', '28'].map((x) => <option key={x} value={x}>{words(x)}</option>)}</Select></Field>
        <fieldset className="flex flex-wrap gap-2 sm:col-span-4">
          <legend className="mb-2 text-sm font-medium text-slate-700">Services covered</legend>
          {tariffs.data?.map((t) => (
            <label key={t.id} className="flex min-h-11 items-center gap-2 rounded-lg px-3 ring-1 ring-slate-300 has-checked:bg-brand-50 has-checked:ring-brand-600">
              <input type="checkbox" checked={covered.includes(t.id!)} onChange={(e) => setCovered(e.target.checked ? [...covered, t.id!] : covered.filter((x) => x !== t.id))} />
              {t.name}
            </label>
          ))}
        </fieldset>
        <div className="sm:col-span-4"><ErrorNote error={create.error} /></div>
        <Button type="submit" variant="secondary" disabled={!covered.length || create.isPending}>Add package</Button>
      </form>
    </Card>
  )
}
