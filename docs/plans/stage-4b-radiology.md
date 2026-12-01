# Stage 4b: radiology

Requirement RAD in [../technical-requirements.md](../technical-requirements.md).

## Decisions
- One imaging procedure per order, placed on an open visit or stay.
- Status: `ORDERED → SCHEDULED → PERFORMED → REPORTED → SIGNED`; `ORDERED/SCHEDULED → CANCELLED`.
- A report is a draft until signed. A signed report never changes: an addendum is a new report with a reason, signed again.
- Drafts are visible only to holders of `rad.report`; others see the latest signed report.
- Marking a report critical raises an alert at once. Removing the tick later does not withdraw it; it must be acknowledged.
- The charge is a draft bill created when the study is performed.
- Mock PACS: an `ImagingArchive` port that returns a study identifier. No images are stored or shown.
- Not covered: modality or room clash checks, pregnancy and contrast screening, DICOM.

## Permissions
| Permission | Roles (plus super administrator) |
|---|---|
| `rad.read` | doctor, nurse, radiology technician, radiologist |
| `rad.order` | doctor |
| `rad.perform` | radiology technician, radiologist |
| `rad.report` | radiologist |
| `rad.catalog` (hospital-wide) | radiologist |

## API (`/api/v1/radiology`)
`GET|POST /procedures` · `POST /orders {encounterId, procedureId, priority, clinicalNotes}` ·
`GET /orders?facilityId=|patientId=|encounterId=` · `GET /orders/{id}` · `POST /orders/{id}/schedule|perform|cancel` ·
`PUT /orders/{id}/report` · `POST /orders/{id}/sign` · `GET /alerts?facilityId=` · `POST /alerts/{reportId}/acknowledge`
