import { useMutation, useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { inr, time, todayISO, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Skeleton, Table } from '../ui'
import PackagesCard from './PackagesCard'

const billTone = { DRAFT: 'amber', FINAL: 'amber', PAID: 'green', CANCELLED: 'red' } as const

/** Cashier desk: today's bills (newest first) and a new bill for any patient. */
export default function Billing() {
  const { can } = useAuth()
  const facilityId = useFacilityId()
  const navigate = useNavigate()
  const [date, setDate] = useState(todayISO())
  const [query, setQuery] = useState('')
  const bills = useQuery({
    queryKey: ['bills', facilityId, date],
    enabled: !!facilityId,
    refetchInterval: 30_000,
    queryFn: () => api<Schemas['BillView'][]>(`/bills?facilityId=${facilityId}&date=${date}`),
  })
  const search = useMutation({ mutationFn: () => api<Schemas['PatientSummary'][]>('/patients/search', { method: 'POST', body: { query } }) })
  const create = useMutation({
    mutationFn: (patientId: string) => api<Schemas['BillView']>('/bills', { method: 'POST', body: { patientId, facilityId } }),
    onSuccess: (b) => navigate(`/bills/${b.id}`),
  })
  const due = (bills.data ?? []).filter((b) => b.status === 'DRAFT' || b.status === 'FINAL')

  return (
    <>
      <PageTitle>Billing</PageTitle>
      <div className="space-y-6">
        {can('billing.create') && (
          <Card title="New bill">
            <form className="flex gap-3" onSubmit={(e) => { e.preventDefault(); if (query.trim().length >= 2) search.mutate() }}>
              <Input placeholder="Patient MRN, mobile or name" value={query} onChange={(e) => setQuery(e.target.value)} aria-label="Find patient for bill" />
              <Button type="submit" variant="secondary">Find</Button>
            </form>
            <ErrorNote error={search.error ?? create.error} />
            <ul className="mt-2 divide-y divide-slate-100">
              {search.data?.map((p) => (
                <li key={p.id} className="flex items-center gap-3 py-2">
                  <span className="font-mono text-sm">{p.mrn}</span><span>{p.name}</span>
                  <Button className="ml-auto" onClick={() => create.mutate(p.id!)}>Start bill</Button>
                </li>
              ))}
            </ul>
          </Card>
        )}
        <Card title={`Awaiting payment: ${due.length}`} actions={<Field label="Date"><Input type="date" value={date} onChange={(e) => setDate(e.target.value)} /></Field>}>
          <ErrorNote error={bills.error} />
          {bills.isLoading ? <Skeleton /> : (
            <Table head={['Time', 'Bill', 'Patient', 'Total', 'Balance', 'Status']} empty={bills.data?.length === 0}>
              {bills.data?.map((b) => (
                <tr key={b.id}>
                  <td>{time(b.createdAt)}</td>
                  <td><Link className="font-medium text-brand-700 hover:underline" to={`/bills/${b.id}`}>{b.billNumber ?? 'Draft'}</Link></td>
                  <td>{b.patient?.name} <span className="font-mono text-sm text-slate-500">{b.patient?.mrn}</span></td>
                  <td>{inr(b.total)}</td>
                  <td>{inr(b.balance)}</td>
                  <td><Badge tone={billTone[b.status!]}>{b.status}</Badge></td>
                </tr>
              ))}
            </Table>
          )}
        </Card>
        {can('tariff.manage') && <PackagesCard />}
      </div>
    </>
  )
}
