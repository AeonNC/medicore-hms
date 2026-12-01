import { useId, useLayoutEffect, useRef, useState, type ButtonHTMLAttributes, type ComponentProps, type FormEvent, type ReactNode } from 'react'
import { ApiError } from './api/client'
import { words } from './words'

// Small set of shared, touch-friendly (44px) primitives. Keep page code free of styling decisions.

const variants = {
  primary: 'bg-brand-600 text-white hover:bg-brand-700',
  secondary: 'bg-white text-slate-800 ring-1 ring-slate-300 hover:bg-slate-100',
  danger: 'bg-white text-red-700 ring-1 ring-red-300 hover:bg-red-50',
}

export function Button({ variant = 'primary', className = '', ...props }: ButtonHTMLAttributes<HTMLButtonElement> & { variant?: keyof typeof variants }) {
  return (
    <button
      className={`inline-flex h-11 items-center justify-center gap-2 rounded-lg px-4 font-medium disabled:opacity-50 ${variants[variant]} ${className}`}
      {...props}
    />
  )
}

const control = 'h-11 w-full rounded-lg border border-slate-300 bg-white px-3 focus:outline-2 focus:outline-brand-600'

/** The browser's own message, shown beside the control instead of in a bubble; the first wrong one gets the focus. */
function useFieldError() {
  const [error, setError] = useState('')
  const id = useId()
  return {
    error,
    id,
    control: { 'aria-invalid': error ? true : undefined, 'aria-describedby': error ? id : undefined },
    invalid: (e: FormEvent<HTMLInputElement | HTMLSelectElement>) => {
      e.preventDefault()
      const el = e.currentTarget
      setError(el.validationMessage)
      if (el.form?.querySelector('input:invalid, select:invalid, textarea:invalid') === el) el.focus()
    },
    clear: () => setError(''),
  }
}

/** A width given by the caller goes to the wrapper; the control fills it. */
const wrapper = (className: string) => `block ${/(^| )w-/.test(className) ? '' : 'w-full'} ${className}`

const FieldMessage = ({ id, error }: { id: string; error: string }) =>
  error ? <span id={id} className="mt-1 block text-sm text-red-700">{error}</span> : null

export function Input({ className = '', onChange, onInvalid, ...props }: ComponentProps<'input'>) {
  const field = useFieldError()
  return (
    <span className={wrapper(className)}>
      <input className={control} {...props} {...field.control}
             onInvalid={(e) => { field.invalid(e); onInvalid?.(e) }}
             onChange={(e) => { field.clear(); onChange?.(e) }} />
      <FieldMessage id={field.id} error={field.error} />
    </span>
  )
}

export function Select({ className = '', onChange, onInvalid, ...props }: ComponentProps<'select'>) {
  const field = useFieldError()
  return (
    <span className={wrapper(className)}>
      <select className={control} {...props} {...field.control}
              onInvalid={(e) => { field.invalid(e); onInvalid?.(e) }}
              onChange={(e) => { field.clear(); onChange?.(e) }} />
      <FieldMessage id={field.id} error={field.error} />
    </span>
  )
}

export function Field({ label, error, children }: { label: string; error?: string; children: ReactNode }) {
  return (
    <label className="block space-y-1">
      <span className="text-sm font-medium text-slate-700">{label}</span>
      {children}
      {error && <span className="block text-sm text-red-700">{error}</span>}
    </label>
  )
}

export function Card({ title, actions, children }: { title?: string; actions?: ReactNode; children: ReactNode }) {
  return (
    <section className="rounded-xl bg-white p-5 ring-1 ring-slate-200">
      {(title || actions) && (
        <header className="mb-4 flex flex-wrap items-center justify-between gap-4">
          <h2 className="text-xl font-semibold">{title}</h2>
          {actions}
        </header>
      )}
      {children}
    </section>
  )
}

export function Table({ head, children, empty }: { head: string[]; children: ReactNode; empty?: boolean }) {
  const table = useRef<HTMLTableElement>(null)
  // On narrow screens the header row is hidden and each cell shows its column name instead (see .stack in index.css).
  useLayoutEffect(() => {
    table.current?.querySelectorAll<HTMLTableCellElement>('tbody td').forEach((td) => { td.dataset.label = head[td.cellIndex] ?? '' })
  })
  return (
    <div className="@container overflow-x-auto">
      <table ref={table} className="stack w-full text-left text-sm">
        <thead className="border-b border-slate-200 text-slate-500">
          <tr>{head.map((h) => <th key={h} className="py-2 pr-4 font-medium">{h}</th>)}</tr>
        </thead>
        <tbody className="divide-y divide-slate-100 [&_td]:py-3 [&_td]:pr-4">{children}</tbody>
      </table>
      {empty && <p className="py-8 text-center text-slate-500">Nothing here yet.</p>}
    </div>
  )
}

export const Badge = ({ children, tone = 'slate' }: { children: ReactNode; tone?: 'slate' | 'green' | 'red' | 'amber' }) => {
  const tones = { slate: 'bg-slate-100 text-slate-700', green: 'bg-green-100 text-green-800', red: 'bg-red-100 text-red-800', amber: 'bg-amber-100 text-amber-800' }
  return <span className={`inline-block rounded-md px-2 py-0.5 text-sm font-medium ${tones[tone]}`}>{words(children)}</span>
}

export function ErrorNote({ error }: { error: unknown }) {
  if (!error) return null
  const api = error instanceof ApiError ? error : undefined
  const message = api ? api.message : 'Something went wrong. Check your connection and try again.'
  return (
    <div role="alert" className="rounded-lg bg-red-50 p-3 text-sm text-red-800 ring-1 ring-red-200">
      <p>{message}</p>
      {!!api?.fieldErrors.length && (
        <ul>{api.fieldErrors.map((f) => <li key={f.field}>{fieldName(f.field)}: {f.message}</li>)}</ul>
      )}
      {api && api.status >= 500 && !!api.details.requestId && <p>Reference: {String(api.details.requestId)}</p>}
      {api?.code === 'VERSION_CONFLICT' && <Button variant="secondary" className="mt-2" onClick={() => location.reload()}>Reload</Button>}
    </div>
  )
}

/** "callerPhone" as "Caller phone". */
const fieldName = (field: string) => {
  const text = field.replace(/\[\d+\]/g, '').replace(/([a-z])([A-Z])/g, '$1 $2').replace(/\./g, ' ').toLowerCase()
  return text.charAt(0).toUpperCase() + text.slice(1)
}

export const Skeleton = () => <div className="h-24 animate-pulse rounded-lg bg-slate-100" />

export const PageTitle = ({ children }: { children: ReactNode }) => <h1 className="mb-6 text-2xl font-semibold">{children}</h1>
