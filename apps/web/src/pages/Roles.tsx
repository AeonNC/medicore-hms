import { useQuery } from '@tanstack/react-query'
import { api, type Schemas } from '../api/client'
import { Badge, Card, ErrorNote, PageTitle, Skeleton, Table } from '../ui'

export default function Roles() {
  const roles = useQuery({ queryKey: ['roles'], queryFn: () => api<Schemas['RoleView'][]>('/admin/roles') })
  return (
    <>
      <PageTitle>Roles &amp; permissions</PageTitle>
      <Card>
        <ErrorNote error={roles.error} />
        {roles.isLoading ? <Skeleton /> : (
          <Table head={['Role', 'Permissions']}>
            {roles.data?.map((r) => (
              <tr key={r.code}>
                <td className="font-medium">{r.name}<div className="font-mono text-xs text-slate-500">{r.code}</div></td>
                <td><div className="flex flex-wrap gap-1">{r.permissions?.map((p) => <Badge key={p}>{p}</Badge>)}</div></td>
              </tr>
            ))}
          </Table>
        )}
      </Card>
    </>
  )
}
