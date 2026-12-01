import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Input, PageTitle, Select, Skeleton } from '../ui'

type Row = Schemas['DietRow']

const DIETS: Record<string, string> = {
  NORMAL: 'Normal', SOFT: 'Soft', LIQUID: 'Liquid', DIABETIC: 'Diabetic', LOW_SALT: 'Low salt', RENAL: 'Renal',
  NIL_BY_MOUTH: 'Nil by mouth', OTHER: 'Other',
}
const MEALS = [['BREAKFAST', 'Breakfast'], ['LUNCH', 'Lunch'], ['DINNER', 'Dinner']]

export default function Diet() {
  const facilityId = useFacilityId()
  const qc = useQueryClient()
  const list = useQuery({
    queryKey: ['diet', facilityId], enabled: !!facilityId, refetchInterval: 60_000,
    queryFn: () => api<Row[]>(`/diet/ward-list?facilityId=${facilityId}`),
  })
  const act = useMutation({
    mutationFn: ({ path, body }: { path: string; body: unknown }) => api(path, { method: 'POST', body }),
    onSettled: () => qc.invalidateQueries({ queryKey: ['diet'] }),
  })
  return (
    <>
      <PageTitle>Diet and meals</PageTitle>
      <ErrorNote error={list.error ?? act.error} />
      {list.isLoading && <Skeleton />}
      {list.data?.length === 0 && <p className="text-slate-500">No inpatients now.</p>}
      <div className="grid gap-4 lg:grid-cols-2">
        {list.data?.map((r) => <Stay key={r.admissionId} row={r} act={(path, body) => act.mutate({ path, body })} />)}
      </div>
    </>
  )
}

function Stay({ row, act }: { row: Row; act: (path: string, body: unknown) => void }) {
  const { can } = useAuth()
  const [dietType, setDietType] = useState(row.dietType ?? 'NORMAL')
  const [instructions, setInstructions] = useState('')
  const who = row.patient?.name
  const nil = row.dietType === 'NIL_BY_MOUTH'
  return (
    <Card title={`${row.wardName} · ${row.bedCode}`}>
      <p className="font-medium">{who} <span className="font-normal text-slate-500">{row.patient?.mrn}</span></p>
      <p className="my-2">
        {row.dietType ? <Badge tone={nil ? 'red' : 'green'}>{DIETS[row.dietType]}</Badge> : <Badge tone="amber">No diet ordered</Badge>}
        {row.instructions && <span className="ml-2">{row.instructions}</span>}
      </p>
      {!!row.foodAllergies?.length && <p className="mb-2 rounded-lg bg-red-50 p-2 font-medium text-red-800">Food allergy: {row.foodAllergies.join(', ')}</p>}
      {row.withheld && <p className="mb-2 text-amber-900">Restricted record: ask the ward about allergies and instructions.</p>}
      {can('diet.serve') && row.orderId && !nil && (
        <div className="flex flex-wrap gap-2">
          {MEALS.map(([meal, label]) => {
            const served = row.delivered?.includes(meal)
            return (
              <Button key={meal} variant="secondary" disabled={served} aria-label={`${label} delivered to ${who}`}
                      onClick={() => act(`/diet/orders/${row.orderId}/meals`, { meal })}>
                {served ? `${label} ✓` : label}
              </Button>
            )
          })}
        </div>
      )}
      {can('diet.order') && (
        <details className="mt-2">
          <summary className="flex min-h-11 cursor-pointer items-center font-medium text-brand-700">Order diet for {who}</summary>
          <form className="grid gap-3 sm:grid-cols-3" onSubmit={(e) => {
            e.preventDefault()
            act('/diet/orders', { admissionId: row.admissionId, dietType, instructions })
            setInstructions('')
          }}>
            <Select aria-label={`Diet for ${who}`} value={dietType} onChange={(e) => setDietType(e.target.value)}>
              {Object.entries(DIETS).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
            </Select>
            <Input aria-label={`Diet instructions for ${who}`} placeholder="Instructions (optional)" value={instructions} onChange={(e) => setInstructions(e.target.value)} />
            <Button type="submit">Order diet</Button>
          </form>
        </details>
      )}
    </Card>
  )
}
