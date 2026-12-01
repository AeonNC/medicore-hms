import { lazy, Suspense, useState } from 'react'
import { Navigate, NavLink, Outlet, Route, Routes } from 'react-router'
import { useAuth } from './auth'
import { Button, Skeleton } from './ui'
import { NAV } from './nav'
import { LoadState, NotFound, useTitle } from './shell'
import { words } from './words'

const Account = lazy(() => import('./pages/Account'))
const Admission = lazy(() => import('./pages/Admission'))
const BillDetail = lazy(() => import('./pages/BillDetail'))
const BloodRequest = lazy(() => import('./pages/BloodRequest'))
const Dispense = lazy(() => import('./pages/Dispense'))
const Encounter = lazy(() => import('./pages/Encounter'))
const Home = lazy(() => import('./pages/Home'))
const ImagingOrder = lazy(() => import('./pages/ImagingOrder'))
const LabOrder = lazy(() => import('./pages/LabOrder'))
const Login = lazy(() => import('./pages/Login'))
const MyWork = lazy(() => import('./pages/MyWork'))
const PatientDetail = lazy(() => import('./pages/PatientDetail'))
const PayRun = lazy(() => import('./pages/PayRun'))
const Surgery = lazy(() => import('./pages/Surgery'))

export default function App() {
  return (
    <Routes>
      <Route path="/login" element={<Suspense fallback={<Skeleton />}><Login /></Suspense>} />
      <Route element={<Shell />}>
        <Route index element={<Home />} />
        <Route path="/account" element={<Account />} />
        <Route path="/my-work" element={<MyWork />} />
        {NAV.map((n) => (
          <Route key={n.to} path={n.to} element={<Guard permission={n.permission}>{n.element}</Guard>} />
        ))}
        <Route path="/payroll/:id" element={<Guard permission="payroll.manage"><PayRun /></Guard>} />
        <Route path="/patients/:id" element={<Guard permission="patient.read"><PatientDetail /></Guard>} />
        <Route path="/encounters/:id" element={<Guard permission="encounter.read"><Encounter /></Guard>} />
        <Route path="/inpatient/:id" element={<Guard permission="admission.read"><Admission /></Guard>} />
        <Route path="/lab/:id" element={<Guard permission="lab.read"><LabOrder /></Guard>} />
        <Route path="/radiology/:id" element={<Guard permission="rad.read"><ImagingOrder /></Guard>} />
        <Route path="/theatre/:id" element={<Guard permission="ot.read"><Surgery /></Guard>} />
        <Route path="/blood-bank/:id" element={<Guard permission="bb.read"><BloodRequest /></Guard>} />
        <Route path="/bills/:id" element={<Guard permission="billing.read"><BillDetail /></Guard>} />
        <Route path="/pharmacy/:id" element={<Guard permission="pharmacy.dispense"><Dispense /></Guard>} />
        <Route path="*" element={<NotFound />} />
      </Route>
    </Routes>
  )
}

function Guard({ permission, children }: { permission: string; children: React.ReactNode }) {
  return useAuth().can(permission) ? children : <Navigate to="/" replace />
}

function Shell() {
  const { me, loading, can, logout } = useAuth()
  const [menuOpen, setMenuOpen] = useState(false)
  useTitle()
  if (loading) return <div className="p-8"><Skeleton /></div>
  if (!me) return <Navigate to="/login" replace />
  // The server gives no permissions until this is done, so nothing else is offered.
  if (me.setupRequired) {
    return (
      <main className="mx-auto max-w-xl p-4 sm:p-6">
        <div className="mb-6 flex justify-end"><Button variant="secondary" onClick={logout}>Sign out</Button></div>
        <Suspense fallback={<Skeleton />}><Account /></Suspense>
      </main>
    )
  }

  return (
    <div className="min-h-screen lg:grid lg:grid-cols-[15rem_1fr]">
      <aside className="border-b border-slate-200 bg-white p-4 lg:min-h-screen lg:border-r lg:border-b-0">
        <div className="flex items-center justify-between gap-4 lg:mb-6">
          <NavLink to="/" onClick={() => setMenuOpen(false)} className="text-xl font-bold text-brand-700">MediCore HMS</NavLink>
          <Button variant="secondary" className="lg:hidden" aria-expanded={menuOpen} onClick={() => setMenuOpen(!menuOpen)}>Menu</Button>
        </div>
        <nav className={`${menuOpen ? 'mt-4 grid' : 'hidden'} gap-1 sm:grid-cols-3 lg:mt-0 lg:flex lg:flex-col`}>
          {NAV.filter((n) => can(n.permission)).map((n) => (
            <NavLink
              key={n.to}
              to={n.to}
              onClick={() => setMenuOpen(false)}
              className={({ isActive }) => `rounded-lg px-3 py-2.5 font-medium ${isActive ? 'bg-brand-50 text-brand-700' : 'text-slate-700 hover:bg-slate-100'}`}
            >
              {n.label}
            </NavLink>
          ))}
        </nav>
      </aside>
      <div className="min-w-0">
        <header className="flex flex-wrap items-center justify-end gap-4 border-b border-slate-200 bg-white px-4 py-3 sm:px-6">
          <div className="text-right text-sm">
            <div className="font-medium">{me.name}</div>
            <div className="text-slate-500">{me.roles?.map(words).join(', ')}</div>
          </div>
          <NavLink to="/my-work" className="inline-flex min-h-11 items-center font-medium text-brand-700 hover:underline">My work</NavLink>
          <NavLink to="/account" className="inline-flex min-h-11 items-center font-medium text-brand-700 hover:underline">My account</NavLink>
          <Button variant="secondary" onClick={logout}>Sign out</Button>
        </header>
        <main className="mx-auto max-w-6xl p-4 sm:p-6">
          <LoadState />
          <Suspense fallback={<Skeleton />}><Outlet /></Suspense>
        </main>
      </div>
    </div>
  )
}
