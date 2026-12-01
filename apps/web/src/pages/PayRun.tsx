import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { inr } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton } from '../ui'
import { monthName, PayLines, printPayslip } from './Payslip'

type Action = { path: string; method?: string; body?: unknown }

export default function PayRun() {
  const { id } = useParams()
  const { can } = useAuth()
  const qc = useQueryClient()
  const navigate = useNavigate()
  const view = useQuery({ queryKey: ['pay-run', id], queryFn: () => api<Schemas['PayRunView']>(`/payroll/runs/${id}`) })
  // Every change answers with the whole run, so the figures on screen are always the stored ones.
  const act = useMutation({
    mutationFn: ({ path, method = 'POST', body }: Action) => api<Schemas['PayRunView']>(path, { method, body }),
    onSuccess: (next) => { qc.setQueryData(['pay-run', id], next); qc.invalidateQueries({ queryKey: ['pay-runs'] }) },
  })
  const discard = useMutation({
    mutationFn: () => api(`/payroll/runs/${id}`, { method: 'DELETE' }),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['pay-runs'] }); navigate('/payroll') },
  })

  if (view.isLoading) return <Skeleton />
  const run = view.data?.run
  if (!run) return <ErrorNote error={view.error} />
  const draft = run.status === 'DRAFT'

  return (
    <>
      <p className="mb-2"><Link className="inline-flex min-h-11 items-center text-brand-700 underline" to="/payroll">Back to payroll</Link></p>
      <PageTitle>Pay run, {monthName(run.month)}</PageTitle>
      <div className="space-y-6">
        <Card title={draft ? 'Draft' : 'Finalised'} actions={draft && (
          <div className="flex flex-wrap gap-2">
            <Button variant="secondary" onClick={() => act.mutate({ path: `/payroll/runs/${id}/recalculate` })}>Recalculate</Button>
            <Button variant="danger" onClick={() => confirm('Delete this draft?') && discard.mutate()}>Delete draft</Button>
            {can('payroll.finalise') && (
              <Button onClick={() => confirm('Finalise and lock this month? Nothing in it can be changed afterwards.')
                && act.mutate({ path: `/payroll/runs/${id}/finalise` })}>Finalise and lock</Button>
            )}
          </div>
        )}>
          <p>{run.people} payslips · Earnings {inr(run.earnings)} · Deductions {inr(run.deductions)} · <b>Net {inr(run.net)}</b></p>
          <p className="text-sm text-slate-500">
            Prepared by {run.createdBy}{run.finalisedBy && `, finalised by ${run.finalisedBy}`}
          </p>
          <ErrorNote error={act.error ?? discard.error} />
          {!!view.data?.leftOut?.length && (
            <p className="mt-3 rounded-lg bg-amber-50 p-3 text-amber-900">No salary set, so not paid: {view.data.leftOut.join(', ')}</p>
          )}
          {!!view.data?.warnings?.length && (
            <ul className="mt-3 rounded-lg bg-amber-50 p-3 text-amber-900">{view.data.warnings.map((w) => <li key={w}>{w}</li>)}</ul>
          )}
        </Card>
        {view.data?.payslips?.map((slip) => (
          <Card key={slip.id} title={`${slip.fullName} (${slip.employeeCode})`}
                actions={<Button variant="secondary" onClick={() => printPayslip(slip)}>Print or save as PDF</Button>}>
            <p className="mb-3 text-sm text-slate-500">
              {slip.number && <><Badge tone="green">{slip.number}</Badge> </>}
              Days employed {slip.employedDays} · Unpaid days {slip.unpaidDays}{slip.unpaidTyped && ' (typed)'}
            </p>
            <PayLines slip={slip} remove={draft ? (line) => act.mutate({ path: `/payroll/adjustments/${line}`, method: 'DELETE' }) : undefined} />
            {draft && <Changes slip={slip} totals={run.method === 'TOTALS'} act={(a) => act.mutate(a)} />}
          </Card>
        ))}
      </div>
    </>
  )
}

function Changes({ slip, totals, act }: { slip: Schemas['PayslipView']; totals: boolean; act: (a: Action) => void }) {
  const [adjustment, setAdjustment] = useState({ name: '', kind: 'EARNING', amount: '', reason: '' })
  const [days, setDays] = useState(String(slip.unpaidDays))
  const who = slip.fullName
  return (
    <div className="mt-4 space-y-3">
      {totals && (
        <form className="flex flex-wrap items-end gap-3" onSubmit={(e) => {
          e.preventDefault()
          act({ path: `/payroll/payslips/${slip.id}/unpaid-days`, method: 'PUT', body: { days: days === '' ? null : Number(days) } })
        }}>
          <Field label={`Unpaid days for ${who}`}><Input type="number" min={0} step={0.5} value={days} onChange={(e) => setDays(e.target.value)} /></Field>
          <Button variant="secondary" type="submit">Set unpaid days</Button>
        </form>
      )}
      <details>
        <summary className="flex min-h-11 cursor-pointer items-center font-medium text-brand-700">Add an adjustment for {who}</summary>
        <form className="grid items-end gap-3 sm:grid-cols-5" onSubmit={(e) => {
          e.preventDefault()
          act({ path: `/payroll/payslips/${slip.id}/adjustments`, body: { ...adjustment, amount: Number(adjustment.amount) } })
          setAdjustment({ name: '', kind: 'EARNING', amount: '', reason: '' })
        }}>
          <Field label="Adjustment name"><Input value={adjustment.name} onChange={(e) => setAdjustment({ ...adjustment, name: e.target.value })} /></Field>
          <Field label="Type">
            <Select value={adjustment.kind} onChange={(e) => setAdjustment({ ...adjustment, kind: e.target.value })}>
              <option value="EARNING">Earning</option><option value="DEDUCTION">Deduction</option>
            </Select>
          </Field>
          <Field label="Amount"><Input type="number" min={0.01} step={0.01} value={adjustment.amount} onChange={(e) => setAdjustment({ ...adjustment, amount: e.target.value })} /></Field>
          <Field label="Reason"><Input value={adjustment.reason} onChange={(e) => setAdjustment({ ...adjustment, reason: e.target.value })} /></Field>
          <Button type="submit" disabled={!adjustment.name || !adjustment.amount || !adjustment.reason}>Add adjustment</Button>
        </form>
      </details>
    </div>
  )
}
