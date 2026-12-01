# Data model

Migrations: `apps/backend/src/main/resources/db/migration`, applied by Flyway (history in schema `flyway`).
Never edit an applied migration; add a new `V<n>__<module>_<change>.sql`.

**Conventions**
- One schema per module: `org`, `iam`, `access`, `audit`, and later `patient`, `clinical`, `pharmacy` and the rest.
- `id uuid` primary key, UUIDv7, assigned by the application or an offline client.
- Standard columns: `created_at, created_by, updated_at, updated_by, version, deleted_at`.
- Soft delete via `deleted_at`, with partial unique indexes `WHERE deleted_at IS NULL`.
- Enums are `text` with a `CHECK` constraint, which is easier to evolve than Postgres enum types.
- Append-only tables (audit; later stock ledger, vitals, medication administration, payments) are corrected by adding new
  rows, never by updating old ones.

**Phase 0 tables**

| Table | Purpose |
|---|---|
| `org.hospital`, `org.facility`, `org.department` | Organization hierarchy |
| `iam.user_account` | Staff login: Argon2id hash, lockout counters, home facility |
| `iam.recovery_code` | Single-use two-factor recovery codes, hashed (V18, with the password and TOTP columns on `user_account`) |
| `iam.refresh_token` | SHA-256 of the refresh token, family id, used/revoked timestamps |
| `access.permission`, `access.role`, `access.role_permission` | RBAC reference configuration (seeded by V2) |
| `access.user_role` | Role grant, optionally scoped to a facility |
| `audit.audit_log` | Who did what, when and from where; hash chain in `chain_pos`/`prev_hash`/`hash` |

**Phase 1 tables**

| Table | Purpose |
|---|---|
| `patient.patient` | Demographics; MRN `MC-YY-NNNNNNNN` from `patient.mrn_seq`; `search_name` (generated, trigram index) |
| `patient.patient_identifier`, `emergency_contact`, `insurance_policy` | Value lists owned by the patient row; ABHA is unique across patients |
| `patient.allergy`, `patient.consent` | Clinical safety facts and per-purpose consent (with withdrawal) |
| `patient.document` | Scans (bytea, SHA-256, ≤ 10 MB) behind a small API; move to object storage when volume demands |
| `patient.break_glass` | Emergency access grants with reason and expiry |
| `hr.staff` | Staff and doctor profiles, optional link to a user account |
| `org.ward`, `org.bed` | Wards and beds with housekeeping status |
| `sched.availability` | Weekly OPD sessions per doctor |
| `sched.appointment` | Unique `(doctor_id, start_at)` for active booked slots: double booking is impossible |
| `sched.token_counter`, `sched.queue_token` | Atomic per-doctor, per-day token numbers |

Encrypted columns end in `_enc` (AES-256-GCM, `v1:` prefix); `*_hash` columns are HMAC-SHA256 blind indexes for exact search.
Identifier, contact and insurance lists have no audit columns of their own; they change only through `PUT /patients/{id}`,
which is audited (`PATIENT_UPDATE`) against the patient.

**Phase 2 tables**

| Table | Purpose |
|---|---|
| `clinical.icd10` | Code list; ships a 24-code DEMO subset (`demo = true`), full list via `hms.py import-icd10` |
| `clinical.encounter` | One OPD visit per checked-in appointment: triage priority, chief complaint, follow-up |
| `clinical.vital_sign` | Append-only measurements with plausibility CHECKs and the recorder's name |
| `clinical.clinical_note` | SOAP note; signed notes are locked, amendments point to the note they supersede (`amends_id`) |
| `clinical.diagnosis` | ICD-10 coded, provisional/final, one primary; never deleted (`ENTERED_IN_ERROR`) |
| `clinical.prescription`, `prescription_item` | Structured lines (form, route, dose, frequency, days); allergy override reason kept |
| `clinical.referral` | Referral to a department with urgency and reason |
| `billing.tariff` | Price list with GST rate (healthcare services are mostly exempt: 0%) |
| `billing.bill`, `bill_item` | Lines with discount + reason and GST on the discounted value; totals kept on the bill |
| `billing.payment` | Append-only receipts; `paid ≤ total` is a database CHECK |
| `billing.number_series` | Atomic consecutive numbers per series and financial year |

**Phase 3 tables**

| Table | Purpose |
|---|---|
| `core.number_series` | Consecutive document numbers per series and financial year (INV, RCP, PO, GRN, DSP) |
| `inventory.item` | Item master for drugs and consumables: generic name, form, strength, unit, HSN, GST, schedule, reorder level |
| `inventory.supplier`, `inventory.store` | Suppliers (GSTIN) and stores per facility (central, pharmacy, ward) |
| `inventory.batch` | Batch number, expiry, MRP (GST inclusive) and purchase price; unique per item |
| `inventory.stock` | Quantity per store and batch, `CHECK (quantity >= 0)`, rows locked during every movement |
| `inventory.stock_ledger` | Append-only (trigger) movement history with signed quantity, balance after, reference, patient, actor and witness |
| `inventory.purchase_order(_line)`, `inventory.grn(_line)` | Purchasing and goods receipt with received quantities per PO line |
| `pharmacy.dispense(_line)` | Dispensing per prescription line and batch, substitution reason, returned quantity, link to the pharmacy bill |
| `pharmacy.controlled_register` (view) | The stock ledger restricted to NDPS / Schedule X items |

Vital signs map to LOINC: temperature 8310-5, heart rate 8867-4, respiratory rate 9279-1, systolic BP 8480-6,
diastolic BP 8462-4, SpO₂ 59408-5, body weight 29463-7, body height 8302-2.

FHIR R4 alignment (planned): Patient, Encounter, Observation (LOINC), Condition (ICD-10), MedicationRequest/Dispense/Administration,
ServiceRequest, DiagnosticReport, Consent, Coverage, AuditEvent.

**Phase 4 tables**

| Table | Purpose |
|---|---|
| `inpatient.admission` | One stay, tied to an `IPD` encounter; one active admission per bed and per patient (unique indexes) |
| `inpatient.bed_stay` | Which bed from when to when, and why the patient moved |
| `inpatient.medication_administration` | Append-only MAR: given, held, refused or not available, with an order snapshot and the nurse |
| `inpatient.medication_error` | Append-only: strikes out a wrong MAR entry without changing it |
| `inpatient.discharge_summary` | Draft until discharge, then signed |

**Laboratory tables** (V19)

| Table | Purpose |
|---|---|
| `lab.test` | Catalog: specimen, unit, normal and critical limits, price |
| `lab.lab_order`, `lab.order_item` | One specimen per order with its sample number; tests copied as defined when ordered |
| `lab.result` | Append-only values; a correction points at the result it replaces |
| `lab.critical_alert` | Raised at entry for a critical value, open until acknowledged |

**Radiology tables** (V20)

| Table | Purpose |
|---|---|
| `radiology.procedure` | Procedure list with modality and price |
| `radiology.imaging_order` | One procedure per order, with accession number and study identifier |
| `radiology.report` | Draft until signed; addenda point at the report they replace; carries the critical alert |

**Bed charges and refunds** (V21, V22): `org.ward.daily_rate` and `gst_rate`; `inpatient.bed_charge` (one row per billed
night, so none is billed twice); append-only `billing.refund` and `billing.bill.refunded` (never above `paid`).

**Packages, claims, matching** (V23): `billing.package` and `package_item`; `billing.reconciliation` (one row per matched
receipt or refund); `insurance.claim` and `claim_bill` (a bill is on one live claim). Payments may have mode `INSURANCE`.

**Supplier returns and assets** (V24): `inventory.supplier_return` and `supplier_return_line` (ledger movement
`SUPPLIER_RETURN_OUT`); `asset.asset` and append-only `asset.asset_event`.

**Emergency** (V25): `emergency.visit` over a `clinical.encounter` of type `EMERGENCY` (a closed visit has exactly one
outcome, by CHECK); `patient.patient.same_as` links an unidentified record to the person's earlier one.

**Operation theatre** (V26): `theatre.theatre`, `theatre.surgery` (exclusion constraints stop a theatre or surgeon being
double booked), `theatre.checklist` (each stage once), append-only `theatre.note`. Needs the `btree_gist` extension.

**Blood bank** (V27): `bloodbank.donor`, `donation` (with its screening results), `unit`, `request`, append-only
`crossmatch`, and `issue` (a unit is out at most once, by unique index).

**Ward care** (V29): admission status `CANCELLED`; witness columns on `inpatient.medication_administration`; append-only
`inpatient.nursing_note` and `inpatient.fluid_entry` (a wrong entry is struck out).

**Roster, leave and attendance** (V30, schema `hr`): `work_profile` (weekly off, joining and leaving dates), `shift`,
`roster_entry` (an exclusion constraint stops overlapping shifts), `holiday`, `leave_type`, `leave_request`,
`attendance_mark` (one per person per day), `attendance_method` (per facility, from a month) and `locked_month`.

**Payroll** (V31, schema `pay`): `component`, `salary_structure` with `salary_line` (a change starts from a month), `run`
(one per facility per month), `payslip` and `payslip_line` with names and amounts copied. Triggers refuse any change to
a finalised run.

**Support services** (V32): `housekeeping.task` (raised by a trigger on `org.bed`), `diet.diet_order` and `diet.delivery`,
`ambulance.vehicle` and `ambulance.trip` (caller phone and pickup encrypted; one active trip per vehicle).

**Birth and death records** (V33): `registry.event`, with details as JSON. Triggers refuse deletes, and changes to
anything closed other than marking a registered record superseded.

**Public website** (V34): `website.appointment_request` (phone and message encrypted; not linked to a patient) and
`website.daily_count` (day, page, event, total).

**Integrations** (V35): `integration.message` (what the stand-ins would have sent; contacts and text encrypted), `payment_intent`;
payment mode `ONLINE`. **Portal** (V36): `portal.account` (password hash, lock) and `portal.code` (one-time codes, hashed).

**Privacy** (V38): `privacy.request` (a patient's request with its due date) and `privacy.incident` (a breach and when notices went).
V37 makes `audit.seal()` and `audit.verify()` run with the owner's rights so the application account needs no right to change
audit rows. V39 adds a plain index on the start of patient names.
