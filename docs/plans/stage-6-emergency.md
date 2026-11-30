# Stage 6: emergency department

Requirement ER in [../technical-requirements.md](../technical-requirements.md).

## Decisions
- An arrival needs a facility, a duty doctor and a complaint. It opens an `EMERGENCY` visit at once, so vitals, notes,
  prescriptions, lab and imaging work exactly as elsewhere.
- Unidentified patients get a record named "Unknown" with sex and estimated age.
- Triage categories: immediate, very urgent, urgent, standard, non-urgent. The board lists untriaged first, then by
  category, then by arrival.
- Status: `WAITING → IN_TREATMENT → CLOSED`. Closing needs one outcome and a note: discharged, admitted, transferred,
  left before completion, or died. "Admitted" needs a current admission. No draft clinical note may be open.
- One open emergency visit per patient. The visit cannot be finished any other way.
- Registering an arrival is never blocked by a restricted record (care comes first); the board hides the name and
  complaint, and opening the record still needs access or break-glass.
- Matching an unknown patient to an existing record links the two and copies active allergies to the emergency record.
  The records are **not merged**.
- Not covered: billing of emergency care, ambulance handover (stage 11), death certificate (stage 12), mass-casualty mode.

## Permissions
| Permission | Roles (plus super administrator) |
|---|---|
| `emergency.read` | doctor, nurse, receptionist |
| `emergency.register` | doctor, nurse, receptionist |
| `emergency.triage` | doctor, nurse |
| `emergency.close` | doctor |

## API (`/api/v1/emergency/visits`)
`GET ?facilityId=` · `GET /{id}` · `POST` · `POST /{id}/triage {category}` · `/start {bay}` · `/close {outcome, note}` ·
`/identify {patientId}`
