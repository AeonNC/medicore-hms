import { useState } from 'react'
import { type Schemas } from '../api/client'
import { todayISO } from '../shared'
import { Badge, Button, Field, Input, Select } from '../ui'

export type LeaveBody = { typeId: string; from: string; to: string; halfDay: boolean; reason: string }

export function LeaveStatus({ status }: { status?: string }) {
  const tone = status === 'APPROVED' ? 'green' : status === 'PENDING' ? 'amber' : status === 'REJECTED' ? 'red' : 'slate'
  const words: Record<string, string> = { PENDING: 'Waiting', APPROVED: 'Approved', REJECTED: 'Rejected', CANCELLED: 'Cancelled' }
  return <Badge tone={tone}>{words[status ?? ''] ?? status}</Badge>
}

/** Leave type and dates; `children` adds fields in front (HR chooses the person). */
export function LeaveForm({ types, submit, disabled, children }: {
  types: Schemas['LeaveTypeView'][]
  submit: (body: LeaveBody) => void
  disabled?: boolean
  children?: React.ReactNode
}) {
  const [typeId, setTypeId] = useState('')
  const [from, setFrom] = useState(todayISO())
  const [to, setTo] = useState(todayISO())
  const [halfDay, setHalfDay] = useState(false)
  const [reason, setReason] = useState('')
  const chosen = typeId || types.find((t) => t.active)?.id || ''
  return (
    <form className="grid gap-3 sm:grid-cols-3" onSubmit={(e) => { e.preventDefault(); submit({ typeId: chosen, from, to: halfDay ? from : to, halfDay, reason }) }}>
      {children}
      <Field label="Leave type">
        <Select value={chosen} onChange={(e) => setTypeId(e.target.value)}>
          {types.filter((t) => t.active).map((t) => <option key={t.id} value={t.id}>{t.name} ({t.paid ? 'paid' : 'unpaid'})</option>)}
        </Select>
      </Field>
      <Field label="First day"><Input type="date" value={from} onChange={(e) => { setFrom(e.target.value); if (to < e.target.value) setTo(e.target.value) }} /></Field>
      <Field label="Last day"><Input type="date" value={halfDay ? from : to} min={from} disabled={halfDay} onChange={(e) => setTo(e.target.value)} /></Field>
      <label className="flex h-11 items-center gap-2"><input type="checkbox" checked={halfDay} onChange={(e) => setHalfDay(e.target.checked)} /> Half day</label>
      <div className="sm:col-span-2"><Input aria-label="Reason" placeholder="Reason (optional)" value={reason} onChange={(e) => setReason(e.target.value)} /></div>
      <Button type="submit" disabled={!chosen || disabled}>Request leave</Button>
      {types.every((t) => !t.active) && <p className="self-center text-sm text-slate-500 sm:col-span-2">HR has not set up any leave types yet.</p>}
    </form>
  )
}
