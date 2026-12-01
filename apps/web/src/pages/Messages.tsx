import { useQuery } from '@tanstack/react-query'
import { api, type Schemas } from '../api/client'
import { dateTime } from '../shared'
import { Card, ErrorNote, PageTitle, Skeleton, Table } from '../ui'
import { words } from '../words'

/** What the stand-in connections would have sent. Real connections will send from this list. */
export default function Messages() {
  const list = useQuery({ queryKey: ['messages'], refetchInterval: 60_000, queryFn: () => api<Schemas['SentMessageView'][]>('/integrations/messages') })
  return (
    <>
      <PageTitle>Messages sent</PageTitle>
      <Card>
        <p className="mb-3 text-sm text-slate-500">
          Nothing leaves the hospital yet: each message is only recorded here. Sign-in codes are never shown.
        </p>
        <ErrorNote error={list.error} />
        {list.isLoading ? <Skeleton /> : (
          <Table head={['When', 'Kind', 'To', 'Message']} empty={list.data?.length === 0}>
            {list.data?.map((m) => (
              <tr key={m.id}>
                <td>{dateTime(m.at)}</td>
                <td>{words(m.channel!)}<div className="text-sm text-slate-500">{words(m.purpose!)}</div></td>
                <td>{m.recipient}</td>
                <td className="whitespace-pre-line break-words">{m.body?.replaceAll('\r', '\n')}</td>
              </tr>
            ))}
          </Table>
        )}
      </Card>
    </>
  )
}
