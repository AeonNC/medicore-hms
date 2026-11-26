import Appointments from './pages/Appointments'
import Audit from './pages/Audit'
import Beds from './pages/Beds'
import Billing from './pages/Billing'
import Consult from './pages/Consult'
import Dashboard from './pages/Dashboard'
import Departments from './pages/Departments'
import Inpatients from './pages/Inpatients'
import Items from './pages/Items'
import Patients from './pages/Patients'
import Pharmacy from './pages/Pharmacy'
import Purchasing from './pages/Purchasing'
import Queue from './pages/Queue'
import Roles from './pages/Roles'
import Staff from './pages/Staff'
import Stock from './pages/Stock'
import Triage from './pages/Triage'
import Users from './pages/Users'

/** Single source for navigation and route guards: an item is shown and reachable only with its permission. */
export const NAV = [
  { to: '/dashboard', label: 'Dashboard', permission: 'dashboard.opd', element: <Dashboard /> },
  { to: '/consult', label: 'My consultations', permission: 'note.write', element: <Consult /> },
  { to: '/triage', label: 'Triage & vitals', permission: 'vitals.write', element: <Triage /> },
  { to: '/patients', label: 'Patients', permission: 'patient.read', element: <Patients /> },
  { to: '/appointments', label: 'Appointments', permission: 'appointment.read', element: <Appointments /> },
  { to: '/queue', label: 'OPD queue', permission: 'queue.read', element: <Queue /> },
  { to: '/inpatient', label: 'Inpatients', permission: 'admission.read', element: <Inpatients /> },
  { to: '/billing', label: 'Billing', permission: 'billing.read', element: <Billing /> },
  { to: '/pharmacy', label: 'Pharmacy', permission: 'pharmacy.dispense', element: <Pharmacy /> },
  { to: '/stock', label: 'Stock', permission: 'inventory.read', element: <Stock /> },
  { to: '/purchasing', label: 'Purchasing', permission: 'grn.receive', element: <Purchasing /> },
  { to: '/items', label: 'Items & suppliers', permission: 'inventory.read', element: <Items /> },
  { to: '/beds', label: 'Bed board', permission: 'bed.read', element: <Beds /> },
  { to: '/staff', label: 'Staff', permission: 'staff.read', element: <Staff /> },
  { to: '/admin/departments', label: 'Departments', permission: 'org.read', element: <Departments /> },
  { to: '/admin/users', label: 'Users', permission: 'user.read', element: <Users /> },
  { to: '/admin/roles', label: 'Roles', permission: 'role.read', element: <Roles /> },
  { to: '/audit', label: 'Audit log', permission: 'audit.read', element: <Audit /> },
]
