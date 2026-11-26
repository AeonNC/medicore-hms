import { useInfiniteQuery, useMutation } from '@tanstack/react-query'
import { api, type Schemas } from '../api/client'
import { Badge, Button, Card, ErrorNote, PageTitle, Skeleton, Table } from '../ui'

const tone = { SUCCESS: 'green', FAILURE: 'amber', DENIED: 'red' } as const

export default function Audit() {
  const log = useInfiniteQuery({
    queryKey: ['audit'],
    initialPageParam: undefined as number | undefined,
    queryFn: ({ pageParam }) => api<Schemas['AuditEntry'][]>(`/audit-logs?limit=50${pageParam ? `&beforeSeq=${pageParam}` : ''}`),
    getNextPageParam: (last) => (last.length === 50 ? last[last.length - 1].seq : undefined),
  })
  const verify = useMutation({ mutationFn: () => api<Schemas['Verification']>('/audit-logs/verify') })
  const rows = log.data?.pages.flat() ?? []

  return (
    <>
      <PageTitle>Audit log</PageTitle>
      <div className="space-y-6">
        <Card
          title="Integrity"
          actions={<Button variant="secondary" onClick={() => verify.mutate()} disabled={verify.isPending}>Verify hash chain</Button>}
        >
          <ErrorNote error={verify.error} />
          {verify.data ? (
            verify.data.ok
              ? <p className="text-green-800">Intact: {verify.data.checked} sealed entries verified.</p>
              : <p className="font-semibold text-red-800">Tampering detected at entry #{verify.data.firstBad}. Escalate to the privacy officer.</p>
          ) : <p className="text-slate-600">Every change is chained with SHA-256. Verify re-computes the whole chain.</p>}
        </Card>

        <Card>
          <ErrorNote error={log.error} />
          {log.isLoading ? <Skeleton /> : (
            <Table head={['#', 'When', 'Action', 'Resource', 'Outcome', 'Actor']} empty={rows.length === 0}>
              {rows.map((r) => (
                <tr key={r.seq}>
                  <td className="text-slate-500">{r.seq}</td>
                  <td className="whitespace-nowrap">{new Date(r.occurredAt!).toLocaleString('en-IN')}</td>
                  <td className="font-mono">{r.action}</td>
                  <td>{r.resourceType}</td>
                  <td><Badge tone={tone[r.outcome as keyof typeof tone] ?? 'slate'}>{r.outcome}</Badge></td>
                  <td className="font-mono text-xs text-slate-500">{r.actorId?.slice(0, 8) ?? 'system'}</td>
                </tr>
              ))}
            </Table>
          )}
          {log.hasNextPage && (
            <Button variant="secondary" className="mt-4" onClick={() => log.fetchNextPage()} disabled={log.isFetchingNextPage}>Load older</Button>
          )}
        </Card>
      </div>
    </>
  )
}
