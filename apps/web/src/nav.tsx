import Ambulance from './pages/Ambulance'
import Appointments from './pages/Appointments'
import AssetRegister from './pages/AssetRegister'
import AttendanceBoard from './pages/AttendanceBoard'
import Audit from './pages/Audit'
import Beds from './pages/Beds'
import BloodBank from './pages/BloodBank'
import Billing from './pages/Billing'
import Consult from './pages/Consult'
import Dashboard from './pages/Dashboard'
import Departments from './pages/Departments'
import Diet from './pages/Diet'
import Emergency from './pages/Emergency'
import Housekeeping from './pages/Housekeeping'
import Inpatients from './pages/Inpatients'
import Insurance from './pages/Insurance'
import Items from './pages/Items'
import Lab from './pages/Lab'
import LeaveDesk from './pages/LeaveDesk'
import Matching from './pages/Matching'
import Patients from './pages/Patients'
import Payroll from './pages/Payroll'
import Pharmacy from './pages/Pharmacy'
import Purchasing from './pages/Purchasing'
import Queue from './pages/Queue'
import Radiology from './pages/Radiology'
import Records from './pages/Records'
import Roles from './pages/Roles'
import Roster from './pages/Roster'
import Staff from './pages/Staff'
import Stock from './pages/Stock'
import Theatre from './pages/Theatre'
import Triage from './pages/Triage'
import Users from './pages/Users'

/** Single source for navigation and route guards: an item is shown and reachable only with its permission. */
export const NAV = [
  { to: '/dashboard', label: 'Dashboard', permission: 'dashboard.opd', element: <Dashboard /> },
  { to: '/consult', label: 'My consultations', permission: 'note.write', element: <Consult /> },
  { to: '/triage', label: 'Triage & vitals', permission: 'vitals.write', element: <Triage /> },
  { to: '/emergency', label: 'Emergency', permission: 'emergency.read', element: <Emergency /> },
  { to: '/patients', label: 'Patients', permission: 'patient.read', element: <Patients /> },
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
