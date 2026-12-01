/** Abbreviations staff use as they are. */
const KEEP = new Set(('ICU HDU NICU OPD OT OTC NDPS H H1 X MRI CT ECG IV IM SC PO PR SL OD BD TDS QID HS STAT SOS FFP CRYO PRBC ML MG GST ' +
  'CGHS ECHS ESIC PMJAY ABHA IT TPA UPI NEFT HR').split(' '))
const SPECIAL: Record<string, string> = { XRAY: 'X-ray' }

/** A stored code in plain words: SUPER_ADMIN becomes "Super admin". Anything that is not a code comes back unchanged. */
export function words<T>(value: T): T | string {
  if (typeof value !== 'string' || !/^[A-Z][A-Z0-9]*(_[A-Z0-9]+)*$/.test(value)) return value
  if (SPECIAL[value]) return SPECIAL[value]
  const text = value.split('_').map((part) => (KEEP.has(part) ? part : part.toLowerCase())).join(' ')
  return text.charAt(0).toUpperCase() + text.slice(1)
}
