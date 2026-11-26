import { Link } from 'react-router'
import { NAV } from '../nav'
import { useAuth } from '../auth'
import { PageTitle } from '../ui'

export default function Home() {
  const { me, can } = useAuth()
  const items = NAV.filter((n) => can(n.permission))
  return (
    <>
      <PageTitle>Welcome, {me?.name}</PageTitle>
      {items.length === 0 && <p className="text-slate-600">Your console will appear here as modules are enabled for your role.</p>}
      <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
        {items.map((n) => (
          <Link key={n.to} to={n.to} className="rounded-xl bg-white p-6 text-lg font-semibold shadow-sm ring-1 ring-slate-200 hover:ring-brand-600">
            {n.label}
          </Link>
        ))}
      </div>
    </>
  )
}
