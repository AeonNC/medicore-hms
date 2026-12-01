import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, type Schemas } from '../api/client'
import { dateTime, day } from '../shared'
import { Badge, Button, Card, ErrorNote, PageTitle, Table } from '../ui'
import { words } from '../words'

const PAGES: Record<string, string> = {
  '/': 'Home', '/services/': 'Services', '/contact/': 'Contact', '/thank-you/': 'Thank you', '/privacy/': 'Privacy policy', '/terms/': 'Terms',
}

/** Requests sent from the public website. Reception phones the person and books them as usual. */
export default function Enquiries() {
  const qc = useQueryClient()
  const requests = useQuery({
    queryKey: ['enquiries'], refetchInterval: 60_000,
    queryFn: () => api<Schemas['EnquiryView'][]>('/website/requests'),
  })
  const counts = useQuery({ queryKey: ['site-counts'], queryFn: () => api<Schemas['SiteCount'][]>('/website/counts') })
  const mark = useMutation({
    mutationFn: ({ id, status }: { id: string; status: string }) => api(`/website/requests/${id}/status`, { method: 'POST', body: { status } }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['enquiries'] }),
  })

  return (
    <>
      <PageTitle>Website requests</PageTitle>
      <div className="space-y-6">
        <Card title="Appointment requests">
          <p className="mb-3 text-sm text-slate-500">Phone the person, then register and book them in the usual way.</p>
          <ErrorNote error={requests.error ?? mark.error} />
          <Table head={['Received', 'Who', 'Asking for', 'Status', '']} empty={requests.data?.length === 0}>
            {requests.data?.map((r) => (
              <tr key={r.id}>
                <td>{dateTime(r.receivedAt)}</td>
                <td className="font-medium">{r.name}<div><a className="inline-flex min-h-11 items-center text-brand-700 underline" href={`tel:${r.phone}`}>{r.phone}</a></div></td>
                <td>
                  {r.service ?? 'Not said'}{r.preferredDate && ` · prefers ${day(r.preferredDate)}`}
                  {r.message && <div className="text-sm text-slate-500">{r.message}</div>}
                </td>
                <td>
                  <Badge tone={r.status === 'NEW' ? 'amber' : r.status === 'SPAM' ? 'red' : 'green'}>{words(r.status)}</Badge>
                  {r.handledBy && <div className="text-sm text-slate-500">{r.handledBy}</div>}
                </td>
                <td>
                  {(r.status === 'NEW' || r.status === 'CONTACTED') && (
                    <div className="flex flex-wrap justify-end gap-2">
                      {r.status === 'NEW' && <Button onClick={() => mark.mutate({ id: r.id!, status: 'CONTACTED' })}>Contacted</Button>}
                      <Button variant="secondary" onClick={() => mark.mutate({ id: r.id!, status: 'CLOSED' })}>Close</Button>
                      <Button variant="danger" onClick={() => mark.mutate({ id: r.id!, status: 'SPAM' })}>Spam</Button>
                    </div>
                  )}
                </td>
              </tr>
            ))}
          </Table>
        </Card>
        <Card title="Website visits, last 30 days">
          <p className="mb-3 text-sm text-slate-500">Counts only visitors who agreed to be counted.</p>
          <ErrorNote error={counts.error} />
          <Table head={['Page', 'What happened', 'Times']} empty={counts.data?.length === 0}>
            {counts.data?.map((c) => (
              <tr key={`${c.page}${c.event}`}><td>{PAGES[c.page!] ?? c.page}</td><td>{words(c.event)}</td><td>{c.total}</td></tr>
            ))}
          </Table>
        </Card>
      </div>
    </>
  )
}
