# Stage 4a: laboratory

Requirement LAB in [../technical-requirements.md](../technical-requirements.md). Radiology is stage 4b.

## Decisions
- One catalog test gives one result (number or text). Panels are ordered as several tests.
- An order covers one specimen type; ordering tests of two specimens makes two orders, so each has one sample number.
- Orders are placed on an open visit or inpatient stay.
- Status: `ORDERED → COLLECTED → RECEIVED → RESULTED → VALIDATED`; `ORDERED → CANCELLED`.
- Results are append-only. A correction is a new row with a reason and needs validation again.
- Values are shown to people without `lab.result` or `lab.validate` only once validated; reports show validated values only.
- A value outside the critical limits raises an alert at entry, before validation, until someone acknowledges it.
- The charge is a draft bill created at sample collection (nothing to undo if an order is cancelled first).
- Sample labels are Code 39 barcodes drawn in the browser; the PDF report is the browser's "Save as PDF". No new libraries.
- Restricted records follow the usual rule, so lab staff without access cannot process them (same as pharmacy today).

## Permissions
| Permission | Roles (plus super administrator) |
|---|---|
| `lab.read` | doctor, nurse, lab technician, pathologist |
| `lab.order` | doctor |
| `lab.collect` | nurse, lab technician |
| `lab.result` | lab technician, pathologist |
| `lab.validate` | pathologist |
| `lab.catalog` (hospital-wide) | pathologist |

## API (`/api/v1/lab`)
`GET /tests` · `POST /tests` · `POST /orders {encounterId, testIds, priority}` · `GET /orders?facilityId=|patientId=|encounterId=` ·
`GET /orders/{id}` · `POST /orders/{id}/collect|receive|cancel|results|validate` · `GET /alerts?facilityId=` ·
`POST /alerts/{id}/acknowledge {note}`

## Order
API tests, server module (`lab`, migration V19), screens (`/lab`, `/lab/:id`, tests card on the visit), browser test, docs.
