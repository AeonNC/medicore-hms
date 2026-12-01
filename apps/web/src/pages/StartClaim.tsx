import { words } from '../words'
import { useMutation, useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { useNavigate } from 'react-router'
import { api } from '../api/client'
import { useFacilityId } from '../shared'
import { Button, ErrorNote, Select } from '../ui'

/** Opens a claim for one of the insurers recorded on the patient. Renders nothing if there are none. */
export default function StartClaim({ patientId }: { patientId: string }) {
  const facilityId = useFacilityId()
  const navigate = useNavigate()
  const insurers = useQuery({ queryKey: ['insurers', patientId], queryFn: () => api<string[]>(`/insurance/insurers?patientId=${patientId}`) })
  const [chosen, setChosen] = useState('')
  const create = useMutation({
    mutationFn: () => api('/insurance/claims', { method: 'POST', body: { patientId, facilityId, insurerName: chosen || insurers.data![0] } }),
    onSuccess: () => navigate('/insurance'),
  })

  if (!insurers.data?.length) return <ErrorNote error={insurers.error} />
  return (
    <div className="mb-4 flex flex-wrap items-center gap-2">
      <Select className="max-w-60" aria-label="Insurer" value={chosen} onChange={(e) => setChosen(e.target.value)}>
        {insurers.data.map((i) => <option key={i} value={i}>{words(i)}</option>)}
      </Select>
      <Button variant="secondary" disabled={create.isPending} onClick={() => create.mutate()}>Start insurance claim</Button>
      <ErrorNote error={create.error} />
    </div>
  )
}
