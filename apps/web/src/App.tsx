import { Navigate, NavLink, Outlet, Route, Routes } from 'react-router'
import { useAuth } from './auth'
import Admission from './pages/Admission'
import BillDetail from './pages/BillDetail'
import Dispense from './pages/Dispense'
import Encounter from './pages/Encounter'
import Home from './pages/Home'
import Login from './pages/Login'
import PatientDetail from './pages/PatientDetail'
import { Button, Skeleton } from './ui'
import { NAV } from './nav'

export default function App() {
  return (
    <Routes>
      <Route path="/login" element={<Login />} />
      <Route element={<Shell />}>
        <Route index element={<Home />} />
        {NAV.map((n) => (
          <Route key={n.to} path={n.to} element={<Guard permission={n.permission}>{n.element}</Guard>} />
        ))}
        <Route path="/patients/:id" element={<Guard permission="patient.read"><PatientDetail /></Guard>} />
        <Route path="/encounters/:id" element={<Guard permission="encounter.read"><Encounter /></Guard>} />
        <Route path="/inpatient/:id" element={<Guard permission="admission.read"><Admission /></Guard>} />
        <Route path="/bills/:id" element={<Guard permission="billing.read"><BillDetail /></Guard>} />
        <Route path="/pharmacy/:id" element={<Guard permission="pharmacy.dispense"><Dispense /></Guard>} />
        <Route path="*" element={<Navigate to="/" replace />} />
      </Route>
    </Routes>
  )
}

function Guard({ permission, children }: { permission: string; children: React.ReactNode }) {
  return useAuth().can(permission) ? children : <Navigate to="/" replace />
}

function Shell() {
  const { me, loading, can, logout } = useAuth()
  if (loading) return <div className="p-8"><Skeleton /></div>
  if (!me) return <Navigate to="/login" replace />

  return (
    <div className="min-h-screen md:grid md:grid-cols-[15rem_1fr]">
      <aside className="border-b border-slate-200 bg-white p-4 md:min-h-screen md:border-r md:border-b-0">
        <NavLink to="/" className="mb-6 block text-xl font-bold text-brand-700">MediCore HMS</NavLink>
        <nav className="flex gap-1 overflow-x-auto md:flex-col">
          {NAV.filter((n) => can(n.permission)).map((n) => (
            <NavLink
              key={n.to}
              to={n.to}
              className={({ isActive }) => `rounded-lg px-3 py-2.5 font-medium whitespace-nowrap ${isActive ? 'bg-brand-50 text-brand-700' : 'text-slate-700 hover:bg-slate-100'}`}
            >
              {n.label}
            </NavLink>
          ))}
        </nav>
      </aside>
      <div>
        <header className="flex items-center justify-end gap-4 border-b border-slate-200 bg-white px-6 py-3">
          <div className="text-right text-sm">
            <div className="font-medium">{me.name}</div>
            <div className="text-slate-500">{me.roles?.join(', ')}</div>
          </div>
          <Button variant="secondary" onClick={logout}>Sign out</Button>
        </header>
        <main className="mx-auto max-w-6xl p-6"><Outlet /></main>
      </div>
    </div>
  )
}
