import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { day, todayISO, useFacilityId } from '../shared'
import { Badge, Button, Card, ErrorNote, Field, Input, PageTitle, Select, Skeleton, Table } from '../ui'

const MARKS = [['PRESENT', 'Present'], ['HALF_DAY', 'Half day'], ['ABSENT', 'Absent']]
const METHODS: Record<string, string> = {
  ROSTER: 'Roster plus exceptions',
  DAILY: 'Daily marking',
  TOTALS: 'Monthly totals',
}
const EXPLAIN: Record<string, string> = {
  ROSTER: 'Rostered staff count as present. Record only absences and half days.',
  DAILY: 'Everyone is marked every working day. An unmarked day is unpaid.',
  TOTALS: 'Unpaid days are typed on the pay run, starting from approved unpaid leave.',
}

export default function AttendanceBoard() {
  const facilityId = useFacilityId()
  const qc = useQueryClient()
  const [date, setDate] = useState(todayISO())
  const [month, setMonth] = useState(todayISO().slice(0, 7))
  const rows = useQuery({
    queryKey: ['attendance', facilityId, date], enabled: !!facilityId && !!date,
    queryFn: () => api<Schemas['AttendanceRow'][]>(`/hr/attendance?facilityId=${facilityId}&date=${date}`),
  })
  const summary = useQuery({
    queryKey: ['attendance-month', facilityId, month], enabled: !!facilityId && !!month,
    queryFn: () => api<Schemas['MonthAttendance']>(`/hr/attendance/month?facilityId=${facilityId}&month=${month}`),
  })
  const method = useQuery({
    queryKey: ['attendance-method', facilityId], enabled: !!facilityId,
    queryFn: () => api<Schemas['MethodView']>(`/hr/attendance/method?facilityId=${facilityId}`),
  })
  const mark = useMutation({
    mutationFn: (body: { staffId: string; status: string }) => api('/hr/attendance', { method: 'PUT', body: { ...body, date } }),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['attendance'] }); qc.invalidateQueries({ queryKey: ['attendance-month'] }) },
  })
  const change = useMutation({
    mutationFn: (value: string) => api('/hr/attendance/method', { method: 'PUT', body: { facilityId, method: value } }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['attendance-method'] }),
  })
  const next = method.data?.next ?? 'ROSTER'

  return (
    <>
      <PageTitle>Attendance</PageTitle>
      <div className="space-y-6">
        <Card title="Method">
          {method.data && (
            <>
              <p className="mb-3">This month: <b>{METHODS[method.data.current!]}</b>. {EXPLAIN[method.data.current!]}</p>
              <div className="max-w-xs">
                <Field label={`From ${day(method.data.nextFrom)}`}>
                  <Select value={next} onChange={(e) => change.mutate(e.target.value)}>
                    {Object.entries(METHODS).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
                  </Select>
                </Field>
              </div>
            </>
          )}
          <ErrorNote error={method.error ?? change.error} />
        </Card>
        <Card title="Day">
          <div className="mb-4 max-w-xs"><Field label="Date"><Input type="date" max={todayISO()} value={date} onChange={(e) => setDate(e.target.value)} /></Field></div>
          <ErrorNote error={rows.error ?? mark.error} />
          {rows.isLoading ? <Skeleton /> : (
            <Table head={['Staff', 'Shift', 'Mark']} empty={rows.data?.length === 0}>
              {rows.data?.map((r) => (
                <tr key={r.staffId}>
                  <td className="font-medium">{r.fullName}<div className="text-sm font-normal text-slate-500">{r.employeeCode}</div></td>
                  <td>
                    {r.shift ?? (r.workingDay ? 'Not rostered' : 'Day off')}
                    {r.leave && <div><Badge tone="amber">{r.leave}</Badge></div>}
                  </td>
                  <td>
                    <div className="flex flex-wrap gap-2">
                      {MARKS.map(([value, label]) => (
                        <Button key={value} variant={r.mark === value ? 'primary' : 'secondary'} aria-pressed={r.mark === value}
                                aria-label={`${label}: ${r.fullName}`} onClick={() => mark.mutate({ staffId: r.staffId!, status: value })}>{label}</Button>
                      ))}
                      {r.selfMarked && <Badge>Self</Badge>}
                    </div>
                  </td>
                </tr>
              ))}
            </Table>
          )}
        </Card>
        <Card title="Month">
          <div className="mb-4 max-w-xs"><Field label="Month"><Input type="month" value={month} onChange={(e) => setMonth(e.target.value)} /></Field></div>
          <ErrorNote error={summary.error} />
          {summary.data && <p className="mb-3 text-sm text-slate-500">Counted by: {METHODS[summary.data.method!]}</p>}
          <Table head={['Staff', 'Days employed', 'Unpaid days', 'Not marked', 'Leave waiting']} empty={summary.data?.staff?.length === 0}>
            {summary.data?.staff?.map((s) => (
              <tr key={s.staffId}>
                <td className="font-medium">{s.fullName}</td>
                <td>{s.employedDays}</td>
                <td>{s.unpaidDays}</td>
                <td>{s.unmarked?.length ? <span title={s.unmarked.map(day).join(', ')}>{s.unmarked.length} days</span> : '—'}</td>
                <td>{s.pendingLeave || '—'}</td>
              </tr>
            ))}
          </Table>
        </Card>
      </div>
    </>
  )
}
