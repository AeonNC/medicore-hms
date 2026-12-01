# Stage 7: operation theatre

Requirement OT in [../technical-requirements.md](../technical-requirements.md).

## Decisions
- A surgery is booked on an open visit or stay: theatre, surgeon (a doctor), anaesthetist (name), procedure, urgency,
  start and length.
- A theatre and a surgeon cannot be double booked. The database enforces it (exclusion constraints), so two people booking
  at once cannot both succeed.
- Status: `BOOKED → IN_PROGRESS → RECOVERY → COMPLETED`; `BOOKED → CANCELLED`.
- Checklists, each recorded once with every item confirmed: pre-operative, sign in, time out (all three before the
  operation can start), sign out (before it can finish).
- Finishing also needs an operation note and an anaesthesia note. Notes are append-only; a correction is a new note and
  the earlier one stays visible.
- If a tariff is chosen at booking, finishing the operation raises a draft bill.
- New role `OT_COORDINATOR`.
- The checklist wording follows the usual surgical safety checklist in short form and **needs review by a clinician**.
- Not covered: equipment or implant stock, anaesthesia charting over time, theatre cleaning time between cases.

## Permissions
| Permission | Roles (plus super administrator) |
|---|---|
| `ot.read` | doctor, nurse, OT coordinator |
| `ot.manage` (theatres) | OT coordinator, hospital administrator |
| `ot.book` | doctor, OT coordinator |
| `ot.checklist` | doctor, nurse |
| `ot.note` (notes, start and finish) | doctor |

## API (`/api/v1/theatre`)
`GET|POST /theatres` · `GET /checklists` · `GET /surgeries?facilityId=&date=` or `?encounterId=` · `GET /surgeries/{id}` ·
`POST /surgeries` · `PUT /surgeries/{id}/slot` · `POST /surgeries/{id}/checklist|start|notes|finish|complete|cancel`
