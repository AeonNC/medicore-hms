import { type Schemas } from '../api/client'
import { inr, printSlip, type SlipLine } from '../shared'

export const monthName = (iso?: string) =>
  iso ? new Date(`${iso}T00:00:00Z`).toLocaleDateString('en-IN', { timeZone: 'UTC', month: 'long', year: 'numeric' }) : '—'

/** Earnings, deductions and net pay of one payslip. */
export function PayLines({ slip, remove }: { slip: Schemas['PayslipView']; remove?: (lineId: string) => void }) {
  return (
    <dl className="grid max-w-md grid-cols-[1fr_auto] gap-x-6 gap-y-1">
      {slip.lines?.map((l) => (
        <div key={l.id} className="contents">
          <dt>
            {l.name}
            {l.adjustment && <span className="text-sm text-slate-500"> (adjustment: {l.reason}) </span>}
            {l.adjustment && remove && (
              <button className="min-h-11 text-red-700 underline" onClick={() => remove(l.id!)}>Remove</button>
            )}
          </dt>
          <dd className="text-right">{l.kind === 'DEDUCTION' && '− '}{inr(l.amount)}</dd>
        </div>
      ))}
      <dt className="border-t border-slate-200 pt-1 font-semibold">Net pay</dt>
      <dd className="border-t border-slate-200 pt-1 text-right font-semibold">{inr(slip.net)}</dd>
    </dl>
  )
}

export function printPayslip(slip: Schemas['PayslipView']) {
  const bold = 'font-weight:700'
  const lines: SlipLine[] = [
    ['MediCore HMS · Payslip', `${bold};font-size:18px`],
    [`${monthName(slip.month)} · ${slip.number ?? 'DRAFT'}`],
    [`${slip.fullName} (${slip.employeeCode})`, bold],
    [`Days employed ${slip.employedDays} · Unpaid days ${slip.unpaidDays}`, 'margin-bottom:12px'],
  ]
  for (const l of slip.lines ?? []) lines.push([`${l.name}${l.adjustment ? ' (adjustment)' : ''}: ${l.kind === 'DEDUCTION' ? '− ' : ''}${inr(l.amount)}`])
  lines.push([`Earnings ${inr(slip.earnings)} · Deductions ${inr(slip.deductions)}`, 'margin-top:8px'], [`Net pay ${inr(slip.net)}`, `${bold};font-size:18px`])
  printSlip(lines)
}
