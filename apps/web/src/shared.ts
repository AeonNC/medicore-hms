import { useQuery } from '@tanstack/react-query'
import { api, type Schemas } from './api/client'
import { useAuth } from './auth'

export const HOSPITAL_TZ = 'Asia/Kolkata'
export const NOTICE_VERSION = 'v1'

/** The user's home facility, or the first facility for hospital-wide accounts. */
export function useFacilityId() {
  const { me } = useAuth()
  const facilities = useQuery({
    queryKey: ['facilities'],
    enabled: !me?.facilityId,
    queryFn: () => api<Schemas['FacilityView'][]>('/org/facilities'),
  })
  return me?.facilityId ?? facilities.data?.[0]?.id
}

export function useDoctors() {
  return useQuery({ queryKey: ['staff', 'DOCTOR'], queryFn: () => api<Schemas['StaffView'][]>('/staff?type=DOCTOR') })
}

export const todayISO = () => new Date().toLocaleDateString('en-CA', { timeZone: HOSPITAL_TZ })

export const time = (iso?: string) =>
  iso ? new Date(iso).toLocaleTimeString('en-IN', { timeZone: HOSPITAL_TZ, hour: '2-digit', minute: '2-digit' }) : '—'

export const dateTime = (iso?: string) =>
  iso ? new Date(iso).toLocaleString('en-IN', { timeZone: HOSPITAL_TZ, dateStyle: 'medium', timeStyle: 'short' }) : '—'

/** Beds of the facility a patient can be put into right now. */
export function useFreeBeds() {
  const facilityId = useFacilityId()
  const wards = useQuery({
    queryKey: ['wards', facilityId],
    enabled: !!facilityId,
    queryFn: () => api<Schemas['WardView'][]>(`/org/facilities/${facilityId}/wards`),
  })
  return (wards.data ?? []).flatMap((w) => (w.beds ?? [])
    .filter((b) => b.status === 'AVAILABLE' || b.status === 'RESERVED')
    .map((b) => ({ id: b.id!, label: `${w.name} · ${b.code}${b.status === 'RESERVED' ? ' (reserved)' : ''}` })))
}

export const ageSex = (p: { ageYears?: number; sex?: string }) => `${p.ageYears ?? '?'}y · ${p.sex?.[0] ?? '?'}`

export type SlipLine = [text: string, style?: string]

/** Opens a print dialog for a receipt-printer slip. Text nodes only: values come from user input and the window shares this origin. */
export function printSlip(lines: SlipLine[]) {
  const w = window.open('', '_blank', 'width=360,height=560')
  if (!w) return
  const body = w.document.body
  body.style.cssText = 'font-family:sans-serif;padding:16px;font-size:14px'
  for (const [text, style] of lines) {
    const div = w.document.createElement('div')
    div.textContent = text
    div.style.cssText = style ?? ''
    body.appendChild(div)
  }
  w.print()
  w.close()
}

export function printToken(token: number, doctor?: string, mrn?: string) {
  const center = 'text-align:center'
  printSlip([
    ['MediCore HMS · OPD', center], [String(token), `${center};font-size:64px;font-weight:700;margin:12px 0`], [doctor ?? '', center],
    [mrn ?? '', `${center};color:#555`], [new Date().toLocaleString('en-IN', { timeZone: HOSPITAL_TZ }), `${center};margin-top:12px;font-size:12px`],
  ])
}

export const inr = (n?: number) => (n ?? 0).toLocaleString('en-IN', { style: 'currency', currency: 'INR' })

/** Stores of the user's facility, optionally of one type; the first one is the default choice. */
export function useStores(type?: 'CENTRAL' | 'PHARMACY' | 'WARD') {
  const facilityId = useFacilityId()
  return useQuery({
    queryKey: ['stores', facilityId],
    enabled: !!facilityId,
    queryFn: () => api<Schemas['StoreView'][]>(`/inventory/stores?facilityId=${facilityId}`),
    select: (stores) => (type ? stores.filter((s) => s.type === type) : stores),
  })
}

/** Days until a date (negative when past), in the hospital's calendar. */
export const daysUntil = (iso?: string) =>
  iso ? Math.round((new Date(iso).getTime() - new Date(todayISO()).getTime()) / 86_400_000) : 0

export const labTone = (status?: string): 'green' | 'red' | 'slate' | 'amber' =>
  status === 'VALIDATED' ? 'green' : status === 'CANCELLED' ? 'red' : status === 'ORDERED' ? 'slate' : 'amber'

export const labStatus: Record<string, string> = {
  ORDERED: 'To collect', COLLECTED: 'Collected', RECEIVED: 'In the lab', RESULTED: 'To validate', VALIDATED: 'Validated', CANCELLED: 'Cancelled',
}

export const imagingTone = (status?: string): 'green' | 'red' | 'slate' | 'amber' =>
  status === 'SIGNED' ? 'green' : status === 'CANCELLED' ? 'red' : status === 'ORDERED' ? 'slate' : 'amber'

export const imagingStatus: Record<string, string> = {
  ORDERED: 'To book', SCHEDULED: 'Booked', PERFORMED: 'To report', REPORTED: 'To sign', SIGNED: 'Signed', CANCELLED: 'Cancelled',
}

export const surgeryTone = (status?: string): 'green' | 'red' | 'slate' | 'amber' =>
  status === 'COMPLETED' ? 'green' : status === 'CANCELLED' ? 'red' : status === 'BOOKED' ? 'slate' : 'amber'

export const surgeryStatus: Record<string, string> = {
  BOOKED: 'Booked', IN_PROGRESS: 'Operating', RECOVERY: 'In recovery', COMPLETED: 'Completed', CANCELLED: 'Cancelled',
}

export const bloodWords: Record<string, string> = {
  PRBC: 'Red cells', WHOLE_BLOOD: 'Whole blood', FFP: 'Plasma (FFP)', PLATELETS: 'Platelets', CRYO: 'Cryoprecipitate',
}

/** A calendar date (no time of day) in words. */
export const day = (iso?: string) =>
  iso ? new Date(`${iso}T00:00:00Z`).toLocaleDateString('en-IN', { timeZone: 'UTC', weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' }) : '—'

export const addDays = (iso: string, n: number) => new Date(Date.parse(`${iso}T00:00:00Z`) + n * 86_400_000).toISOString().slice(0, 10)
