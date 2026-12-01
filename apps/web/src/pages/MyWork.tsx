import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, ApiError, type Schemas } from '../api/client'
import { day, inr, time } from '../shared'
import { Button, Card, ErrorNote, PageTitle, Skeleton, Table } from '../ui'
import { LeaveForm, LeaveStatus, type LeaveBody } from './LeaveParts'
import { monthName, PayLines, printPayslip } from './Payslip'

const MARKS: Record<string, string> = { PRESENT: 'present', ABSENT: 'absent', HALF_DAY: 'half day' }

/** The signed-in staff member's own roster, attendance and leave. */
export default function MyWork() {
  const qc = useQueryClient()
  const work = useQuery({ queryKey: ['my-work'], retry: false, queryFn: () => api<Schemas['MyWorkView']>('/my-work') })
  const done = () => qc.invalidateQueries({ queryKey: ['my-work'] })
  const request = useMutation({ mutationFn: (body: LeaveBody) => api('/my-work/leave', { method: 'POST', body }), onSuccess: done })
  const cancel = useMutation({ mutationFn: (id: string) => api(`/my-work/leave/${id}/cancel`, { method: 'POST' }), onSuccess: done })
  const present = useMutation({ mutationFn: () => api('/my-work/present', { method: 'POST' }), onSuccess: done })

  if (work.isLoading) return <Skeleton />
  if (work.error instanceof ApiError && work.error.code === 'NO_STAFF_RECORD') {
    return <><PageTitle>My work</PageTitle><p>{work.error.message}</p></>
  }
  const w = work.data
  if (!w) return <><PageTitle>My work</PageTitle><ErrorNote error={work.error} /></>
  return (
    <>
      <PageTitle>My work</PageTitle>
      <div className="space-y-6">
        {w.method === 'DAILY' && (
          <Card title="Today">
            {w.canMarkPresent
              ? <Button onClick={() => present.mutate()} disabled={present.isPending}>Mark me present today</Button>
              : <p>{w.todayMark ? `Marked ${MARKS[w.todayMark]}.` : 'Nothing to mark today.'}</p>}
            <ErrorNote error={present.error} />
          </Card>
        )}
        <Card title="My shifts, next four weeks">
          <Table head={['Day', 'Shift', 'Time']} empty={w.shifts?.length === 0}>
            {w.shifts?.map((s) => (
              <tr key={s.id}><td>{day(s.date)}</td><td>{s.shiftName}</td><td>{time(s.startsAt)} – {time(s.endsAt)}</td></tr>
            ))}
          </Table>
        </Card>
        <Card title="Request leave">
          <LeaveForm types={w.types ?? []} submit={(body) => request.mutate(body)} disabled={request.isPending} />
          <ErrorNote error={request.error} />
        </Card>
        <Card title="My leave">
          <ul className="mb-4 flex flex-wrap gap-x-6 gap-y-1 text-sm">
            {w.balances?.map((b) => (
              <li key={b.typeId}><b>{b.name}</b>: {b.used} used{b.left != null && `, ${b.left} left`} this leave year</li>
            ))}
          </ul>
          <ErrorNote error={cancel.error} />
          <Table head={['Dates', 'Type', 'Days', 'Status', '']} empty={w.leave?.length === 0}>
            {w.leave?.map((l) => (
              <tr key={l.id}>
                <td>{day(l.from)}{l.to !== l.from && ` – ${day(l.to)}`}</td>
                <td>{l.typeName}</td>
                <td>{l.days}</td>
                <td><LeaveStatus status={l.status} />{l.decisionNote && <div className="text-sm text-slate-500">{l.decisionNote}</div>}</td>
                <td className="text-right">{l.status === 'PENDING' && <Button variant="secondary" onClick={() => cancel.mutate(l.id!)}>Cancel request</Button>}</td>
              </tr>
            ))}
          </Table>
        </Card>
        <Payslips />
        <Card title="This month so far">
          <p>Unpaid days: <b>{w.month?.unpaidDays}</b> · Requests waiting: <b>{w.month?.pendingLeave}</b></p>
          {!!w.month?.unmarked?.length && <p className="mt-2 text-amber-900">Not marked: {w.month.unmarked.map(day).join(', ')}. Ask HR to correct these.</p>}
        </Card>
      </div>
    </>
  )
}

function Payslips() {
  const slips = useQuery({ queryKey: ['my-payslips'], queryFn: () => api<Schemas['PayslipView'][]>('/my-work/payslips') })
  return (
    <Card title="My payslips">
      <ErrorNote error={slips.error} />
      {slips.data?.length === 0 && <p className="text-slate-500">No payslips yet.</p>}
      {slips.data?.map((slip) => (
        <details key={slip.id} className="border-b border-slate-100">
          <summary className="flex min-h-11 cursor-pointer items-center gap-3 font-medium">
            {monthName(slip.month)} · {inr(slip.net)}
          </summary>
          <p className="mb-2 text-sm text-slate-500">{slip.number} · Unpaid days {slip.unpaidDays}</p>
          <PayLines slip={slip} />
          <div className="my-3"><Button variant="secondary" onClick={() => printPayslip(slip)}>Print or save as PDF</Button></div>
        </details>
      ))}
    </Card>
  )
}
