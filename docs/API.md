# API

Live contract: `/v3/api-docs` (OpenAPI 3) and `/swagger-ui.html`. Base path `/api/v1`.

**Conventions**
- Bearer JWT on every endpoint except login, refresh and logout. Every endpoint declares `@PreAuthorize`; a test enforces this.
- Errors use RFC 9457 Problem Details with `code` (stable) and `requestId`. Validation errors add `fieldErrors[]`.
  Responses never echo submitted values or identifiers.
- `X-Request-Id` is accepted (8–64 chars `[A-Za-z0-9-]`) or generated, then returned and logged.
- URLs carry only opaque UUIDs. Patient search will use `POST …/search`, so names and phone numbers stay out of URLs and logs.
- Business actions get explicit endpoints (`POST /appointments/{id}/check-in`), not status edits.
- Concurrent edits: a version conflict returns `409 VERSION_CONFLICT`.

**Phase 0 endpoints**

| Method & path | Permission |
|---|---|
| `POST /auth/login` → access token + `mc_refresh` cookie | public |
| `POST /auth/refresh` (rotates the cookie) · `POST /auth/logout` | public (cookie) |
| `GET /auth/me` (with `setupRequired`: `PASSWORD`, `TWO_FACTOR` or null, and `twoFactorEnabled`) | authenticated |
| `POST /auth/login` with two-factor on also takes `code` (401 `MFA_REQUIRED`, `MFA_INVALID`) | public |
| `POST /auth/password` `{currentPassword, newPassword}` (400 `WRONG_PASSWORD`, `PASSWORD_UNCHANGED`) | authenticated |
| `POST /auth/2fa/setup` `{password}` · `/enable` `{code}` · `/disable` `{password, code}` (403 `MFA_MANDATORY`) | authenticated |
| `POST /admin/users/{id}/reset-password` · `/reset-2fa` (403 `SELF_RESET`, `TARGET_PRIVILEGED`) | `user.manage` |
| `GET /org/facilities` · `GET /org/facilities/{id}/departments` | `org.read` |
| `POST /org/facilities/{id}/departments` · `DELETE /org/departments/{id}` | `org.manage` |
| `GET /admin/users` | `user.read` |
| `POST /admin/users` | `user.manage` + `role.assign` |
| `GET /admin/roles` | `role.read` |
| `PUT /admin/users/{id}/roles` | `role.assign` |
| `GET /audit-logs` (keyset paging via `beforeSeq`) · `GET /audit-logs/verify` | `audit.read` |

**Phase 1 endpoints**

| Method & path | Permission |
|---|---|
| `POST /patients/search` `{query}` (MRN, 10-digit mobile, 14-digit ABHA, or name) | `patient.read` |
| `POST /patients` (409 `POSSIBLE_DUPLICATE` + `candidates` unless `confirmNotDuplicate`) | `patient.create` |
| `GET /patients/{id}` (audited `PATIENT_VIEW`) · `PUT /patients/{id}` (needs `version`; null lists stay unchanged) | `patient.read` · `patient.update` |
| `POST /patients/{id}/break-glass` `{reasonCode, reason}` → 60 min access to a restricted record | `patient.read` |
| `POST /patients/{id}/allergies` · `POST …/allergies/{aid}/inactivate` | `allergy.write` |
| `POST /patients/{id}/consents` · `POST …/consents/{cid}/withdraw` | `consent.manage` |
| `GET /patients/{id}/documents` · `GET …/documents/{did}/content` · `POST …/documents` (multipart, PDF/JPEG/PNG ≤ 10 MB) | `document.read` · `document.write` |
| `GET /staff?type=&departmentId=` · `POST /staff` · `PUT /staff/{id}` | `staff.read` · `staff.manage` |
| `GET /org/facilities/{id}/wards` (bed board) · `POST …/wards` · `POST /org/wards/{id}/beds` | `bed.read` · `bed.manage` |
| `POST /org/beds/{id}/status` `{status, version}` (housekeeping moves only) | `bed.status` |
| `GET` / `PUT /doctors/{id}/availability` (weekly OPD timetable) | `appointment.read` · `availability.manage` |
| `GET /doctors/{id}/slots?date=` · `GET /appointments?facilityId=` or `doctorId=` `&date=` | `appointment.read` |
| `POST /appointments` (409 `SLOT_UNAVAILABLE` + `alternatives`) · `POST /appointments/walk-in` | `appointment.manage` |
| `POST /appointments/{id}/check-in` · `/cancel` `{reason}` · `/no-show` | `appointment.manage` |
| `GET /doctors/{id}/queue?date=` · `POST /queue/{tokenId}/{call, serve, skip, requeue}` | `queue.read` · `queue.manage` |

**Phase 2 endpoints**

| Method & path | Permission |
|---|---|
| `GET /encounters?facilityId=&date=` or `?patientId=` · `GET /encounters/{id}` · `GET /appointments/{id}/encounter` | `encounter.read` |
| `GET /icd10?q=` (code prefix, words or fuzzy title) | `encounter.read` |
| `POST /encounters/{id}/triage` `{priority, chiefComplaint}` · `POST …/vitals` (plausibility ranges) | `vitals.write` |
| `PUT /encounters/{id}/note` `{noteId?, history, examination, assessment, plan}` (own draft) · `POST …/notes/{nid}/sign` · `…/amend` | `note.write` |
| `POST /encounters/{id}/diagnoses` `{code, kind, primary}` · `POST …/diagnoses/{did}/entered-in-error` | `diagnosis.write` |
| `POST /encounters/{id}/prescriptions` (409 `ALLERGY_CONFLICT` unless `allergyOverride` ≥ 10 chars) · `POST …/{pid}/cancel` | `prescription.write` |
| `POST /encounters/{id}/referrals` `{toDepartmentId, urgency, reason}` | `referral.write` |
| `POST /encounters/{id}/finish` `{followUpOn?, followUpAdvice?}` (needs a signed note, no open draft) | `note.write` |
| `GET /tariffs` · `POST /tariffs` (GST 0/5/12/18/28) | `billing.read` · `tariff.manage` |
| `GET /bills?facilityId=&date=` or `?patientId=` · `GET /bills/{id}` · `POST /bills` · `POST …/items` · `DELETE …/items/{line}` · `POST …/finalize` | `billing.read` · `billing.create` |
| `POST /bills/{id}/items/{line}/discount` `{amount, reason}` | `billing.discount` |
| `POST /bills/{id}/payments` `{amount, mode, reference}` (reference required except cash) | `payment.collect` |
| `POST /bills/{id}/cancel` `{reason}` (unpaid only) | `billing.cancel` |
| `GET /dashboard/opd?facilityId=&date=` | `dashboard.opd` |
| `GET /staff/me` (the signed-in user's staff profile) | `staff.read` |

**Phase 4 endpoints** (all under `/inpatient/admissions`)

| Method & path | Permission |
|---|---|
| `GET ?facilityId=` (current inpatients) or `?patientId=` (all stays) · `GET /{id}` | `admission.read` |
| `POST` `{patientId, doctorId, bedId, reason}` (409 `BED_UNAVAILABLE`, `ALREADY_ADMITTED`) · `POST /{id}/transfer` `{bedId, reason}` | `admission.manage` |
| `GET /{id}/mar` | `encounter.read` |
| `POST /{id}/mar` `{prescriptionId, line, status, note?}` (409 `DOSE_LIMIT`, `ALLERGY_CONFLICT`, `ORDER_CANCELLED`, `COURSE_COMPLETE`) · `POST /{id}/mar/{recordId}/error` `{reason}` | `mar.write` |
| `PUT /{id}/discharge-summary` · `POST /{id}/discharge` (409 `SUMMARY_INCOMPLETE`, `DRAFT_OPEN`) | `discharge.write` |

Vitals, rounds notes, diagnoses and prescriptions use the `/encounters/{encounterId}` endpoints.

**Phase 3 endpoints**

| Method & path | Permission |
|---|---|
| `GET /inventory/items?q=` · `POST /inventory/items` · `PUT /inventory/items/{id}` | `inventory.read` · `item.manage` |
| `GET` / `POST /inventory/suppliers` · `GET /inventory/stores?facilityId=` · `POST /inventory/stores` | `inventory.read` · `item.manage` |
| `GET /inventory/stores/{id}/stock` (per item, per batch) · `…/ledger?itemId=` · `…/alerts` (expired, expiring ≤ 90 days, low stock) | `inventory.read` |
| `GET /inventory/purchase-orders?storeId=` · `POST /inventory/purchase-orders` · `POST …/{id}/order` · `POST …/{id}/cancel` | `inventory.read` · `purchase.manage` |
| `POST /inventory/grns` (409 `OVER_RECEIPT` / `NOT_ON_PO` against a PO) · `GET /inventory/grns?storeId=` | `grn.receive` · `inventory.read` |
| `POST /inventory/transfers` (FEFO, returns batch allocations) | `stock.transfer` |
| `POST /inventory/wastage` `{storeId, batchId, quantity, reason, note?, witness?}` | `stock.wastage` |
| `GET /pharmacy/prescriptions?facilityId=` (waiting) · `GET /pharmacy/prescriptions/{id}` (lines, expected quantities, dispenses) | `pharmacy.dispense` |
| `POST /pharmacy/dispenses` `{prescriptionId, storeId, lines[{prescriptionLine, itemId, quantity, substitutionReason?}], witness?}` | `pharmacy.dispense` |
| `POST /pharmacy/dispenses/{id}/lines/{line}/return` `{quantity, reason, witness?}` | `pharmacy.return` |
| `GET /pharmacy/stores/{id}/controlled-register` | `controlled.read` |

`witness` is `{username, password}` of a second person holding `controlled.witness`; it is required for every movement out
of (and back into) stock of NDPS / Schedule X items.

**State machines**
- Appointment: `BOOKED → CHECKED_IN → IN_CONSULTATION → COMPLETED`; `BOOKED → CANCELLED | NO_SHOW`; `CHECKED_IN → CANCELLED`.
- Queue token: `WAITING → CALLED → SERVED`; `WAITING/CALLED → SKIPPED → CALLED`; `CALLED → WAITING`.
- Bed (manual): `AVAILABLE ↔ RESERVED / CLEANING / MAINTENANCE`; `OCCUPIED` only through admission (Phase 4).
- Encounter: `OPEN → FINISHED`; `OPEN → CANCELLED` when its appointment is cancelled. Finishing completes the appointment and serves the token.
- Clinical note: `DRAFT → SIGNED → AMENDED` (superseded by a signed amendment). Diagnosis: `ACTIVE → ENTERED_IN_ERROR`.
- Prescription: `ACTIVE → PARTIALLY_DISPENSED → DISPENSED`; `ACTIVE → CANCELLED`. A line is complete when the expected quantity
  (tablets/capsules: doses per day × days; STAT: 1) has been given; for syrups, SOS and weekly lines any quantity completes it.
- Purchase order: `DRAFT → ORDERED → PARTIALLY_RECEIVED → RECEIVED`; `DRAFT/ORDERED → CANCELLED`.
- Bill: `DRAFT → FINAL → PAID`; `DRAFT/FINAL → CANCELLED` while unpaid. Numbers `INV/2026-27/000001` and receipts `RCP/…` are consecutive per financial year.

| Code | Status |
|---|---|
| `INVALID_CREDENTIALS`, `SESSION_EXPIRED`, `UNAUTHENTICATED` | 401 |
| `FORBIDDEN`, `PRIVILEGE_ESCALATION` | 403 |
| `ACCOUNT_LOCKED` | 423 |
| `VALIDATION_FAILED` | 400 |
| `VERSION_CONFLICT`, `CONSTRAINT_VIOLATION`, `USERNAME_TAKEN`, `POSSIBLE_DUPLICATE`, `SLOT_UNAVAILABLE`, `INVALID_TRANSITION`, `NOT_TODAY` | 409 |
| `BREAK_GLASS_REQUIRED` | 403 |
| `INVALID_IDENTIFIER`, `DOB_OR_AGE`, `NOT_A_SLOT`, `NOT_A_DOCTOR` | 400 |
| `IMPLAUSIBLE_BP`, `EMPTY_VITALS`, `EMPTY_NOTE`, `UNKNOWN_ICD10`, `FOLLOW_UP_DATE`, `INVALID_GST_RATE`, `DISCOUNT_TOO_HIGH`, `OVERPAYMENT`, `REFERENCE_REQUIRED`, `EMPTY_BILL` | 400 |
| `ENCOUNTER_CLOSED`, `NOTE_LOCKED`, `NOT_SIGNED`, `NOTE_REQUIRED`, `DRAFT_OPEN`, `ALLERGY_CONFLICT`, `INVALID_STATE` | 409 |
| `INSUFFICIENT_STOCK` (+ `available`), `OVER_RECEIPT`, `NOT_ON_PO`, `BATCH_MISMATCH` | 409 |
| `WITNESS_REQUIRED`, `SUBSTITUTION_REASON`, `RETURN_TOO_MANY`, `GENERIC_REQUIRED`, `SAME_STORE`, `PO_MISMATCH` | 400 |
| `WITNESS_INVALID`, `SELF_DISPENSE`, `CONTROLLED_DRUG`, `SELF_ASSIGNMENT`, `TARGET_PRIVILEGED` | 403 |

**Laboratory endpoints** (all under `/lab`)

| Method & path | Permission |
|---|---|
| `GET /tests` · `POST /tests` (hospital-wide) | `lab.read` · `lab.catalog` |
| `POST /orders` `{encounterId, testIds, priority}` (one order per specimen) | `lab.order` |
| `GET /orders?facilityId=` or `patientId=` or `encounterId=` · `GET /orders/{id}` | `lab.read` |
| `POST /orders/{id}/collect` · `/cancel` `{reason}` | `lab.collect` · `lab.order` |
| `POST /orders/{id}/receive` · `/results` `{itemId, value, correctionReason?}` · `/validate` | `lab.result` · `lab.result` · `lab.validate` |
| `GET /alerts?facilityId=` · `POST /alerts/{id}/acknowledge` `{note}` | `lab.read` · `lab.order` or `lab.collect` |

Lab order: `ORDERED → COLLECTED → RECEIVED → RESULTED → VALIDATED`; `ORDERED → CANCELLED`; a correction returns
`VALIDATED → RESULTED`. Errors: `REASON_REQUIRED`, `NUMBER_REQUIRED`, `INVALID_RANGE` (400); `RESULTS_MISSING`,
`TEST_CODE_TAKEN` (409).

**Radiology endpoints** (all under `/radiology`)

| Method & path | Permission |
|---|---|
| `GET /procedures` · `POST /procedures` (hospital-wide) | `rad.read` · `rad.catalog` |
| `POST /orders` `{encounterId, procedureId, priority, clinicalNotes?}` | `rad.order` |
| `GET /orders?facilityId=` or `patientId=` or `encounterId=` · `GET /orders/{id}` | `rad.read` |
| `POST /orders/{id}/schedule` `{scheduledAt}` · `/perform` · `/cancel` `{reason}` | `rad.perform` · `rad.perform` · `rad.order` |
| `PUT /orders/{id}/report` `{findings, impression, critical, addendumReason?}` · `POST /orders/{id}/sign` | `rad.report` |
| `GET /alerts?facilityId=` · `POST /alerts/{reportId}/acknowledge` `{note}` | `rad.read` · `rad.order` |

Imaging order: `ORDERED → SCHEDULED → PERFORMED → REPORTED → SIGNED`; `ORDERED/SCHEDULED → CANCELLED`; an addendum returns
`SIGNED → REPORTED`.

**Bed charges and refunds**

| Method & path | Permission |
|---|---|
| `PUT /org/wards/{id}/rate` `{dailyRate, gstRate}` (204) | `tariff.manage` |
| `POST /inpatient/admissions/{id}/charges` → `{billId, nights, total, unpricedNights}` (409 `NOTHING_TO_BILL`) | `billing.create` |
| `POST /bills/{id}/refunds` `{amount, mode, reference, reason}` (400 `REFUND_TOO_HIGH`) | `billing.refund` |

**Packages, insurance claims, payment matching**

| Method & path | Permission |
|---|---|
| `GET /packages` · `POST /packages` (hospital-wide) · `POST /bills/{id}/package` `{packageId}` | `billing.read` · `tariff.manage` · `billing.create` |
| `GET /insurance/claims?facilityId=` · `GET /insurance/claims/{id}` | `insurance.read` |
| `GET /insurance/insurers?patientId=` · `POST /insurance/claims` `{patientId, facilityId, insurerName}` | `insurance.manage` |
| `POST /insurance/claims/{id}/preauth` · `/preauth-decision` · `/submit` `{billIds}` · `/decision` | `insurance.manage` |
| `POST /insurance/claims/{id}/settle` `{reference}` | `insurance.settle` |
| `GET /reconciliation?facilityId=` · `POST /reconciliation/match` `{facilityId, lines[{reference, amount}]}` | `billing.reconcile` |

Claim: `DRAFT → PREAUTH_REQUESTED → PREAUTH_APPROVED | PREAUTH_REJECTED`; `DRAFT | PREAUTH_APPROVED → SUBMITTED →
APPROVED | REJECTED`; `APPROVED → SETTLED`.

**Supplier returns and assets**

| Method & path | Permission |
|---|---|
| `GET /inventory/supplier-returns?storeId=` · `POST /inventory/supplier-returns` `{supplierId, storeId, reason, lines[{batchId, quantity}], witness?}` (400 `WRONG_SUPPLIER`) | `inventory.read` · `purchase.manage` |
| `GET /assets?facilityId=` · `POST /assets` | `asset.read` · `asset.manage` |
| `POST /assets/{id}/events` `{type: SERVICE/REPAIR/MOVE/RETIRE, note, location?, nextServiceDue?}` | `asset.manage` |

**Emergency endpoints** (all under `/emergency/visits`)

| Method & path | Permission |
|---|---|
| `GET ?facilityId=` (board) · `GET /{id}` | `emergency.read` |
| `POST` `{facilityId, doctorId, patientId or unidentified{sex, ageYears, description?}, complaint, arrivalMode}` | `emergency.register` |
| `POST /{id}/triage` `{category}` · `/start` `{bay?}` | `emergency.triage` |
| `POST /{id}/close` `{outcome, note}` (409 `NOT_ADMITTED`, `DRAFT_OPEN`) | `emergency.close` |
| `POST /{id}/identify` `{patientId}` | `emergency.register` |

Emergency visit: `WAITING → IN_TREATMENT → CLOSED` with one outcome. `POST /encounters/{id}/finish` refuses it
(`USE_OUTCOME`).

**Operation theatre endpoints** (all under `/theatre`)

| Method & path | Permission |
|---|---|
| `GET /theatres?facilityId=` · `POST /theatres` | `ot.read` · `ot.manage` |
| `GET /checklists` · `GET /surgeries?facilityId=&date=` or `?encounterId=` · `GET /surgeries/{id}` | `ot.read` |
| `POST /surgeries` · `PUT /surgeries/{id}/slot` · `POST /surgeries/{id}/cancel` (409 `THEATRE_BUSY`, `SURGEON_BUSY`) | `ot.book` |
| `POST /surgeries/{id}/checklist` `{stage, confirmed[]}` | `ot.checklist` |
| `POST /surgeries/{id}/start` · `/notes` `{kind, text}` · `/finish` · `/complete` (409 `CHECKLIST_INCOMPLETE`, `NOTE_REQUIRED`) | `ot.note` |

Surgery: `BOOKED → IN_PROGRESS → RECOVERY → COMPLETED`; `BOOKED → CANCELLED`.

**Blood bank endpoints** (all under `/blood-bank`)

| Method & path | Permission |
|---|---|
| `GET /donors?facilityId=` · `POST /donors` (400 `DONOR_AGE`) | `bb.donor` |
| `POST /donors/{id}/donations` `{volumeMl, components[]}` (409 `DONOR_DEFERRED`) | `bb.donor` |
| `GET /donations?facilityId=` (awaiting screening) · `POST /donations/{id}/screening` (409 `GROUP_MISMATCH`) | `bb.screen` |
| `GET /units?facilityId=` · `GET /requests?facilityId=` or `?encounterId=` · `GET /requests/{id}` | `bb.read` |
| `POST /requests` `{encounterId, component, units, urgency, reason}` | `bb.request` |
| `POST /requests/{id}/crossmatch` `{unitId, patientAbo, patientRh, compatible}` · `/issue` `{unitId, collectedBy}` | `bb.issue` |
| `POST /requests/{id}/cancel` `{reason}` | `bb.request` or `bb.issue` |
| `POST /units/{id}/return` `{sealIntact, reason}` · `/discard` `{reason}` (204) | `bb.issue` |
| `POST /units/{id}/transfused` `{note}` (204) | `bb.transfuse` |

Issue refuses with 409 `UNIT_NOT_AVAILABLE`, `UNIT_EXPIRED`, `WRONG_COMPONENT`, `CROSSMATCH_REQUIRED` or `INCOMPATIBLE_GROUP`.
Unit: `QUARANTINE → AVAILABLE → RESERVED → ISSUED → TRANSFUSED`; a return goes to `AVAILABLE` or `DISCARDED`.

**Follow-up and donors**

| Method & path | Permission |
|---|---|
| `POST /encounters/{id}/follow-up` `{startAt}` (204; 409 `INVALID_STATE`, `SLOT_UNAVAILABLE`) | `note.write` |
| `POST /blood-bank/donors` also takes `confirmNotDuplicate` (409 `POSSIBLE_DUPLICATE_DONOR`, `DONOR_DEFERRED`) | `bb.donor` |

**Ward care** (under `/inpatient/admissions`)

| Method & path | Permission |
|---|---|
| `POST /{id}/cancel` `{reason}` (409 `CARE_RECORDED`, `NOT_ADMITTED`) | `admission.manage` |
| `GET /overdue-doses?facilityId=` | `mar.write` |
| `POST /{id}/mar` also takes `witness{username, password}` (400 `WITNESS_REQUIRED`) | `mar.write` |
| `GET /{id}/nursing` | `encounter.read` |
| `POST /{id}/nursing/notes` · `/nursing/fluids` · `/nursing/fluids/{entryId}/error` | `mar.write` |

**Roster, leave and attendance** (under `/hr`)

| Method & path | Permission |
|---|---|
| `GET /profiles?facilityId=` | any of the three below |
| `PUT /profiles/{staffId}` `{weeklyOff[], joinedOn, leftOn}` (403 `OWN_RECORD`) | `staff.manage` |
| `GET /shifts?facilityId=` · `POST /shifts` · `PUT /shifts/{id}/active` | `roster.manage` |
| `GET /roster?facilityId=&from=&to=` · `POST /roster` · `DELETE /roster/{id}` · `POST /roster/publish` | `roster.manage` |
| `GET /holidays?facilityId=` | any of the three |
| `POST /holidays` · `DELETE /holidays/{id}` | `roster.manage` |
| `GET /leave-types` · `GET /leave?facilityId=` · `GET /leave/balances?staffId=` | `leave.approve` |
| `POST /leave-types` · `PUT /leave-types/{id}` (hospital-wide grant) | `leave.approve` |
| `POST /leave` · `/leave/{id}/decision` `{approve, note}` · `/leave/{id}/cancel` (403 `OWN_LEAVE`) | `leave.approve` |
| `GET /attendance?facilityId=&date=` · `PUT /attendance` `{staffId, date, status}` | `attendance.manage` |
| `GET /attendance/month?facilityId=&month=yyyy-MM` · `GET`/`PUT /attendance/method` | `attendance.manage` |

Refusals: 409 `SHIFT_CLASH`, `NOT_EMPLOYED`, `MONTH_LOCKED`, `LEAVE_OVERLAP`, `ALLOWANCE_EXCEEDED`, `NO_WORKING_DAYS`,
`NOT_PENDING`; 400 `HALF_DAY_ONE_DATE`, `LEAVE_YEAR`, `FUTURE_DATE`.

**My work** (signed in, with a login linked to an active staff record; 404 `NO_STAFF_RECORD`)

| Method & path | What |
|---|---|
| `GET /my-work` | Own published shifts, leave, balances and this month's unpaid days |
| `POST /my-work/leave` · `/my-work/leave/{id}/cancel` | Request leave; cancel it while waiting |
| `POST /my-work/present` | Mark today (daily marking only; 409 `SELF_MARK_NOT_USED`, `ALREADY_MARKED`) |

**Payroll** (under `/payroll`)

| Method & path | Permission |
|---|---|
| `GET /components` · `POST /components` · `PUT /components/{id}/active` (changes need a hospital-wide grant) | `payroll.manage` |
| `GET /salaries?facilityId=` · `GET /salaries/{staffId}` · `POST /salaries/{staffId}` `{from, basic, lines[]}` | `payroll.manage` |
| `GET /runs?facilityId=` · `POST /runs` `{facilityId, month}` · `GET`/`DELETE /runs/{id}` · `POST /runs/{id}/recalculate` | `payroll.manage` |
| `POST /payslips/{id}/adjustments` · `DELETE /adjustments/{id}` · `PUT /payslips/{id}/unpaid-days` | `payroll.manage` |
| `POST /runs/{id}/finalise` | `payroll.finalise` |
| `GET /my-work/payslips` (own finalised payslips, not under `/payroll`) | signed in |

Refusals: 403 `OWN_SALARY`, `OWN_PAYSLIP`; 409 `RUN_EXISTS`, `RUN_FINALISED`, `MONTH_LOCKED`, `NOT_TOTALS`,
`MONTH_NOT_OVER`, `STALE_DRAFT`, `NEGATIVE_NET`, `NOTHING_TO_PAY`; 400 `FUTURE_MONTH`, `TOO_MANY_DAYS`.

**Housekeeping, diet, ambulance**

| Method & path | Permission |
|---|---|
| `GET /housekeeping/tasks?facilityId=` · `POST /tasks/{id}/assign` `{staffId}` · `/done` (409 `TASK_CLOSED`) | `hk.manage` |
| `GET /diet/ward-list?facilityId=` | `diet.order` or `diet.serve` |
| `POST /diet/orders` `{admissionId, dietType, instructions}` (409 `NOT_ADMITTED`) | `diet.order` |
| `POST /diet/orders/{id}/meals` `{meal}` (409 `ORDER_ENDED`, `NIL_BY_MOUTH`, `ALREADY_DELIVERED`) | `diet.serve` |
| `GET`/`POST /ambulance/vehicles` · `PUT /vehicles/{id}/active` · `GET`/`POST /ambulance/trips` | `amb.manage` |
| `POST /ambulance/trips/{id}/assign` · `/status` · `/cancel` (409 `VEHICLE_BUSY`, `INVALID_STATE`) | `amb.manage` |

**Birth and death records**

| Method & path | Permission |
|---|---|
| `GET /records?facilityId=` · `GET /records/{id}` | `records.write` or `records.verify` |
| `POST /records` · `PUT /records/{id}` (drafts; 400 `FUTURE_DATE`, `DETAILS_REQUIRED`) | `records.write` |
| `POST /records/{id}/cancel` · `/corrections` (409 `NOT_DRAFT`, `NOT_REGISTERED`, `CORRECTION_OPEN`) | `records.write` |
| `POST /records/{id}/register` (403 `OWN_ENTRY`; 409 `DEATH_ALREADY_REGISTERED`) | `records.verify` |

Booking, walk-in and check-in refuse a deceased patient with 409 `PATIENT_DECEASED`.

**Queue push**: `GET /doctors/{id}/queue/stream` (`queue.read`, same facility rule) is a server-sent event stream that
says `changed` and nothing else. It closes after five minutes; the screen reopens it.

**Public website** (no sign-in; rate limited)

| Method & path | What |
|---|---|
| `POST /public/appointment-requests` `{name, phone, service?, preferredDate?, message?, consent, noticeVersion}` | 202, no body (400 `INVALID_PHONE`, `PAST_DATE`; 429 `TOO_MANY_REQUESTS`) |
| `POST /public/events` `{event, page}` | 204; known pages and events only |

**Website requests** (`enquiry.manage`, hospital-wide grant): `GET /website/requests`,
`POST /website/requests/{id}/status` `{status}`, `GET /website/counts`.

**Integrations** (stand-ins)

| Method & path | Permission |
|---|---|
| `GET /integrations/messages` (hospital-wide; contacts masked, sign-in codes hidden) | `integration.view` |
| `GET /integrations/fhir/patients/{id}` (FHIR R4 bundle; 409 `NO_CONSENT`) | `integration.export` |
| `POST /public/payment-webhook` (`X-Signature`, HMAC-SHA256 of the body; 403 if wrong) | gateway |

**Patient portal access** (staff): `GET /patients/{id}/portal`, `POST /patients/{id}/portal/invite` (409 `PORTAL_NOT_ALLOWED`),
`POST /patients/{id}/portal/disable`, all `portal.invite`.

**Patient portal** (`/portal`, its own tokens; staff tokens get 401)

| Method & path | What |
|---|---|
| `POST /portal/activate` `{mrn, code, password}` · `/sign-in` `{mrn, password}` | Token; every failure is 401 `INVALID_SIGN_IN` |
| `POST /portal/sms-code` `{mrn, phone}` (always 202) · `/sms-sign-in` `{mrn, code, password?}` | Off unless `PORTAL_SMS_SIGN_IN`; 409 `SMS_SIGN_IN_OFF` |
| `GET /portal/me` · `/appointments` · `/reports` · `/bills` · `/consents` | The signed-in patient's own; 403 `PORTAL_ACCESS_ENDED` once no longer eligible |
| `POST /portal/bills/{id}/pay` · `/payments/{id}/demo-confirm` | Stand-in payment; 409 `ONLINE_PAYMENT_OFF`, `NOTHING_TO_PAY` |
| `POST /portal/consents` `{purpose, granted}` · `/consents/{id}/withdraw` | Own choices |

**Privacy** (`privacy.manage`, hospital-wide)

| Method & path | What |
|---|---|
| `GET /privacy/requests` · `POST /privacy/requests` `{patientId?, kind, receivedOn?, details}` | Log and list; `overdue` once past the due date |
| `POST /privacy/requests/{id}/status` `{status, note}` | 400 `NOTE_REQUIRED` to close; 409 `ALREADY_CLOSED` |
| `GET /privacy/requests/{id}/export` | The patient's data as one file (access requests; 409 `NOT_AN_ACCESS_REQUEST`) |
| `POST /privacy/requests/{id}/restrict` | Erasure as restriction (erasure requests; 409 `NOT_AN_ERASURE_REQUEST`) |
| `GET /privacy/incidents` · `POST /privacy/incidents` | Breach register with `noticeDeadline` and `overdue` |
| `POST /privacy/incidents/{id}/assess` · `/notify-board` · `/notify-people` · `/close` | 409 `NOT_ASSESSED`, `NOTICES_MISSING`, `ALREADY_CLOSED`; 400 `REASON_REQUIRED` |

**Audit**: `GET /audit-logs/verify` now also returns `anchorsChecked` and `anchorsBad`; `POST /audit-logs/anchor` (`audit.anchor`).
