import { useMutation } from '@tanstack/react-query'
import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router'
import { api, type Schemas } from '../api/client'
import { useAuth } from '../auth'
import { ageSex } from '../shared'
import { Badge, Button, Card, ErrorNote, Input, PageTitle } from '../ui'
import PatientForm from './PatientForm'

/** Reception home: search first, register only when the patient is not found. */
export default function Patients() {
  const { can } = useAuth()
  const [query, setQuery] = useState('')
  const [registering, setRegistering] = useState(false)
  const input = useRef<HTMLInputElement>(null)
  const search = useMutation({
    mutationFn: (q: string) => api<Schemas['PatientSummary'][]>('/patients/search', { method: 'POST', body: { query: q } }),
  })

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === '/' && document.activeElement?.tagName !== 'INPUT') {
        e.preventDefault()
        input.current?.focus()
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])

  return (
    <>
      <PageTitle>Patients</PageTitle>
      <div className="space-y-6">
        <Card>
          <form className="flex gap-3" onSubmit={(e) => { e.preventDefault(); if (query.trim().length >= 2) search.mutate(query) }}>
            <Input ref={input} autoFocus value={query} onChange={(e) => setQuery(e.target.value)}
                   placeholder="Search by MRN, mobile number, ABHA number or name   ( / )" aria-label="Search patients" />
            <Button type="submit" disabled={search.isPending}>Search</Button>
            {can('patient.create') && <Button type="button" variant="secondary" onClick={() => setRegistering(true)}>Register new</Button>}
          </form>
          <ErrorNote error={search.error} />
          {search.data && (
            <ul className="mt-4 divide-y divide-slate-100">
              {search.data.length === 0 && <li className="py-6 text-center text-slate-500">No match. Check the spelling or register the patient.</li>}
              {search.data.map((p) => (
                <li key={p.id}>
                  <Link to={`/patients/${p.id}`} className="flex items-center gap-4 rounded-lg px-2 py-3 hover:bg-slate-50">
                    <span className="font-mono text-sm text-slate-600">{p.mrn}</span>
                    <span className="font-medium">{p.name}</span>
                    <span className="text-slate-500">{ageSex(p)}</span>
                    {p.phoneMasked && <span className="text-slate-500">{p.phoneMasked}</span>}
                    {p.restricted && <Badge tone="amber">Restricted</Badge>}
                  </Link>
                </li>
              ))}
            </ul>
          )}
        </Card>
        {registering && <PatientForm onCancel={() => setRegistering(false)} />}
      </div>
    </>
  )
}
