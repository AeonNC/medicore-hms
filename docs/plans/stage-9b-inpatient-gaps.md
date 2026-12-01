# Stage 9b: inpatient gaps

## Decisions
- **Cancel a wrong admission** (`admission.manage`, reason required) only while nothing clinical has been recorded on the
  stay: no vitals, notes, diagnoses, prescriptions, doses, nursing or fluid entries, orders, surgery, blood requests or
  live bed bill. The bed goes to cleaning; the stay is kept as `CANCELLED`.
- **Overdue doses:** assumed ward times are OD 09:00; BD 09:00, 21:00; TDS 08:00, 14:00, 20:00; QID 06:00, 12:00, 18:00,
  22:00; HS 22:00; STAT when ordered. The list counts times in the last 24 hours, more than an hour past, with no entry of
  any kind. SOS and weekly orders are not listed. **Nursing leadership must confirm the times.**
- **Controlled drugs on the ward:** marking one as given needs a second person with `controlled.witness`. A drug counts as
  controlled if the item master has an NDPS or Schedule X item of that name or generic. Ward stock is not decremented.
- **Nursing notes and intake/output** are append-only (`mar.write` to write, `encounter.read` to read); a wrong fluid entry
  is struck out, not edited.

## API (under `/inpatient/admissions`)
`POST /{id}/cancel {reason}` · `GET /overdue-doses?facilityId=` · `POST /{id}/mar` also takes `witness` ·
`GET /{id}/nursing` · `POST /{id}/nursing/notes` · `/nursing/fluids` · `/nursing/fluids/{entryId}/error`
