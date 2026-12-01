/* oxlint-disable react/only-export-components -- the menu and the screens it loads on demand belong together */
import { lazy } from 'react'

const Ambulance = lazy(() => import('./pages/Ambulance'))
const Appointments = lazy(() => import('./pages/Appointments'))
const AssetRegister = lazy(() => import('./pages/AssetRegister'))
const AttendanceBoard = lazy(() => import('./pages/AttendanceBoard'))
const Audit = lazy(() => import('./pages/Audit'))
const Beds = lazy(() => import('./pages/Beds'))
const BloodBank = lazy(() => import('./pages/BloodBank'))
const Billing = lazy(() => import('./pages/Billing'))
const Consult = lazy(() => import('./pages/Consult'))
const Dashboard = lazy(() => import('./pages/Dashboard'))
const Enquiries = lazy(() => import('./pages/Enquiries'))
const Messages = lazy(() => import('./pages/Messages'))
const Privacy = lazy(() => import('./pages/Privacy'))
const Departments = lazy(() => import('./pages/Departments'))
const Diet = lazy(() => import('./pages/Diet'))
const Emergency = lazy(() => import('./pages/Emergency'))
const Housekeeping = lazy(() => import('./pages/Housekeeping'))
const Inpatients = lazy(() => import('./pages/Inpatients'))
const Insurance = lazy(() => import('./pages/Insurance'))
const Items = lazy(() => import('./pages/Items'))
const Lab = lazy(() => import('./pages/Lab'))
const LeaveDesk = lazy(() => import('./pages/LeaveDesk'))
const Matching = lazy(() => import('./pages/Matching'))
const Patients = lazy(() => import('./pages/Patients'))
const Payroll = lazy(() => import('./pages/Payroll'))
const Pharmacy = lazy(() => import('./pages/Pharmacy'))
const Purchasing = lazy(() => import('./pages/Purchasing'))
const Queue = lazy(() => import('./pages/Queue'))
const Radiology = lazy(() => import('./pages/Radiology'))
const Records = lazy(() => import('./pages/Records'))
const Roles = lazy(() => import('./pages/Roles'))
const Roster = lazy(() => import('./pages/Roster'))
const Staff = lazy(() => import('./pages/Staff'))
const Stock = lazy(() => import('./pages/Stock'))
const Theatre = lazy(() => import('./pages/Theatre'))
const Triage = lazy(() => import('./pages/Triage'))
const Users = lazy(() => import('./pages/Users'))

/** Single source for navigation and route guards: an item is shown and reachable only with its permission. */
export const NAV = [
  { to: '/dashboard', label: 'Dashboard', permission: 'dashboard.opd', element: <Dashboard /> },
  { to: '/consult', label: 'My consultations', permission: 'note.write', element: <Consult /> },
  { to: '/triage', label: 'Triage & vitals', permission: 'vitals.write', element: <Triage /> },
  { to: '/emergency', label: 'Emergency', permission: 'emergency.read', element: <Emergency /> },
  { to: '/patients', label: 'Patients', permission: 'patient.read', element: <Patients /> },
  { to: '/privacy', label: 'Privacy', permission: 'privacy.manage', element: <Privacy /> },
  { to: '/messages', label: 'Messages sent', permission: 'integration.view', element: <Messages /> },
  { to: '/enquiries', label: 'Website requests', permission: 'enquiry.manage', element: <Enquiries /> },
  { to: '/appointments', label: 'Appointments', permission: 'appointment.read', element: <Appointments /> },
  { to: '/queue', label: 'OPD queue', permission: 'queue.read', element: <Queue /> },
  { to: '/inpatient', label: 'Inpatients', permission: 'admission.read', element: <Inpatients /> },
  { to: '/diet', label: 'Diet and meals', permission: 'diet.serve', element: <Diet /> },
  { to: '/housekeeping', label: 'Housekeeping', permission: 'hk.manage', element: <Housekeeping /> },
  { to: '/ambulance', label: 'Ambulance', permission: 'amb.manage', element: <Ambulance /> },
  { to: '/records', label: 'Births and deaths', permission: 'records.write', element: <Records /> },
  { to: '/theatre', label: 'Operation theatre', permission: 'ot.read', element: <Theatre /> },
  { to: '/blood-bank', label: 'Blood bank', permission: 'bb.read', element: <BloodBank /> },
  { to: '/lab', label: 'Laboratory', permission: 'lab.read', element: <Lab /> },
  { to: '/radiology', label: 'Radiology', permission: 'rad.read', element: <Radiology /> },
  { to: '/billing', label: 'Billing', permission: 'billing.read', element: <Billing /> },
  { to: '/insurance', label: 'Insurance claims', permission: 'insurance.read', element: <Insurance /> },
  { to: '/matching', label: 'Payment matching', permission: 'billing.reconcile', element: <Matching /> },
  { to: '/pharmacy', label: 'Pharmacy', permission: 'pharmacy.dispense', element: <Pharmacy /> },
  { to: '/stock', label: 'Stock', permission: 'inventory.read', element: <Stock /> },
  { to: '/purchasing', label: 'Purchasing', permission: 'grn.receive', element: <Purchasing /> },
  { to: '/items', label: 'Items & suppliers', permission: 'inventory.read', element: <Items /> },
  { to: '/assets', label: 'Assets', permission: 'asset.read', element: <AssetRegister /> },
  { to: '/beds', label: 'Bed board', permission: 'bed.read', element: <Beds /> },
  { to: '/staff', label: 'Staff', permission: 'staff.read', element: <Staff /> },
  { to: '/roster', label: 'Roster', permission: 'roster.manage', element: <Roster /> },
  { to: '/leave', label: 'Leave', permission: 'leave.approve', element: <LeaveDesk /> },
  { to: '/attendance', label: 'Attendance', permission: 'attendance.manage', element: <AttendanceBoard /> },
  { to: '/payroll', label: 'Payroll', permission: 'payroll.manage', element: <Payroll /> },
  { to: '/admin/departments', label: 'Departments', permission: 'org.read', element: <Departments /> },
  { to: '/admin/users', label: 'Users', permission: 'user.read', element: <Users /> },
  { to: '/admin/roles', label: 'Roles', permission: 'role.read', element: <Roles /> },
  { to: '/audit', label: 'Audit log', permission: 'audit.read', element: <Audit /> },
]
