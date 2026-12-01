import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import { api, type Schemas } from '../api/client'
import { dateTime, inr, useFacilityId } from '../shared'
import { Button, Card, ErrorNote, PageTitle, Skeleton, Table } from '../ui'

/** One statement line per row: reference, amount. Refunds are negative. */
const parse = (text: string) =>
  text.split('\n').map((l) => l.trim()).filter(Boolean).map((l) => {
    const cut = l.lastIndexOf(',')
    return { reference: l.slice(0, cut).trim(), amount: Number(l.slice(cut + 1).trim()) }
  })

export default function Matching() {
  const qc = useQueryClient()
  const facilityId = useFacilityId()
  const open = useQuery({ queryKey: ['unmatched', facilityId], enabled: !!facilityId, queryFn: () => api<Schemas['UnmatchedEntry'][]>(`/reconciliation?facilityId=${facilityId}`) })
  const [text, setText] = useState('')
  const lines = parse(text)
  const valid = lines.length > 0 && lines.every((l) => l.reference && Number.isFinite(l.amount))
  const match = useMutation({
    mutationFn: () => api<Schemas['MatchResult']>('/reconciliation/match', { method: 'POST', body: { facilityId, lines } }),
    onSuccess: () => { setText(''); qc.invalidateQueries({ queryKey: ['unmatched'] }) },
  })

  return (
    <>
      <PageTitle>Payment matching</PageTitle>
      <div className="space-y-6">
        <Card title="Paste bank statement lines">
          <form onSubmit={(e) => { e.preventDefault(); match.mutate() }}>
            <label className="block space-y-1">
              <span className="text-sm font-medium text-slate-700">One per line: reference, amount (refunds as a negative amount)</span>
              <textarea rows={6} className="w-full rounded-lg border border-slate-300 p-3 font-mono" value={text} onChange={(e) => setText(e.target.value)} placeholder="UPI123456, 450" />
            </label>
            <Button type="submit" className="mt-3" disabled={!valid || match.isPending}>Match</Button>
          </form>
          <ErrorNote error={match.error} />
          {match.data && (
            <div role="status" className="mt-3">
              <p>{match.data.matched} matched.</p>
              {!!match.data.unmatched?.length && <p className="text-amber-800">Not found: {match.data.unmatched.map((l) => `${l.reference} (${l.amount})`).join(', ')}</p>}
            </div>
          )}
        </Card>
        <Card title="Not yet seen on a statement">
          <ErrorNote error={open.error} />
          {open.isLoading ? <Skeleton /> : (
            <Table head={['Receipt or refund', 'Bill', 'How', 'Reference', 'Amount', 'When']} empty={open.data?.length === 0}>
              {open.data?.map((u) => (
                <tr key={u.id}>
                  <td className="font-mono">{u.number}</td><td className="font-mono">{u.billNumber}</td><td>{u.mode}</td>
                  <td className="font-mono">{u.reference}</td><td>{inr(u.amount)}</td><td>{dateTime(u.at)}</td>
                </tr>
              ))}
            </Table>
          )}
        </Card>
      </div>
    </>
  )
}
