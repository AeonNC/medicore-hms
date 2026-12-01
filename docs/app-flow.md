# App flow

Screens and user journeys. **Built** flows match the current code; **Planned** flows are the intended design and may change
when built. Endpoints and state machines are in [API.md](API.md).

## 1. Sign-in and session (Built)

```mermaid
flowchart TD
  A[Open app] --> B{Valid refresh cookie?}
  B -- no --> L[/login/]
  B -- yes --> H[Home: tiles for permitted screens]
  L -- correct --> H
  L -- wrong or locked --> E[Same error message] --> L
  H --> S[Sign out] --> L
```

The access token lasts 10 minutes and is refreshed with the cookie. A screen the user lacks permission for is hidden, and
opening its address returns them home. Unknown addresses also redirect home. Below 1024 px wide the side menu is behind
a **Menu** button.

Users with two-factor sign-in then enter a code (or a recovery code). A temporary password, or required two-factor
set-up, shows only that screen until it is done. **My account** (`/account`) holds password change and two-factor set-up;
administrators reset either from **Users**.

## 2. Screens (Built)

| Path | Screen | Permission |
|---|---|---|
| `/login` | Sign in | public |
| `/` | Home | signed in |
| `/dashboard` | OPD dashboard | `dashboard.opd` |
| `/consult` | My consultations | `note.write` |
| `/triage` | Triage and vitals | `vitals.write` |
| `/patients`, `/patients/:id` | Patient search and record | `patient.read` |
| `/appointments` | Appointments | `appointment.read` |
| `/queue` | OPD queue | `queue.read` |
| `/encounters/:id` | Visit | `encounter.read` |
| `/inpatient`, `/inpatient/:id` | Inpatients and one stay | `admission.read` |
| `/billing`, `/bills/:id` | Bills | `billing.read` |
| `/pharmacy`, `/pharmacy/:id` | Prescriptions to dispense | `pharmacy.dispense` |
| `/stock` | Stock | `inventory.read` |
| `/purchasing` | Purchase orders and goods receipt | `grn.receive` |
| `/items` | Items and suppliers | `inventory.read` |
| `/beds` | Bed board | `bed.read` |
| `/staff` | Staff | `staff.read` |
| `/admin/departments`, `/admin/users`, `/admin/roles` | Administration | `org.read`, `user.read`, `role.read` |
| `/audit` | Audit log | `audit.read` |
| `/insurance` | Insurance claims | `insurance.read` |
| `/matching` | Payment matching | `billing.reconcile` |
| `/assets` | Asset register | `asset.read` |
| `/emergency` | Emergency arrivals and tracking board | `emergency.read` |
| `/theatre`, `/theatre/:id` | Operating list and theatres; one operation | `ot.read` |
| `/blood-bank` | Requests, stock, screening and donors | `bb.read` |
| `/radiology`, `/radiology/:id` | Imaging worklist, alerts, procedures; one order | `rad.read` |
| `/lab`, `/lab/:id` | Lab worklist, alerts, catalog; one order | `lab.read` |

## 3. Outpatient visit (Built)

```mermaid
flowchart LR
  R[Search or register patient] --> A[Book appointment or walk-in]
  A --> C[Check in: token, visit and draft bill created]
  C --> T[Nurse: triage and vitals]
  T --> D[Doctor: note, diagnosis, prescription, referral]
  D --> F[Sign note and finish visit]
  F --> B[Cashier: finalise bill, take payment, receipt]
  F --> P[Pharmacist: dispense]
```

Branches: possible duplicate at registration; slot already taken (alternatives offered); allergy conflict on prescribing
(written reason needed); restricted record (break-glass for doctors and nurses).

## 4. Pharmacy and stock (Built)

```mermaid
flowchart LR
  PO[Purchase order] --> G[Goods receipt: batch and expiry] --> S[(Store stock)]
  S --> TR[Transfer to pharmacy or ward]
  S --> DI[Dispense earliest expiry first] --> RT[Return]
  S --> W[Wastage]
```

Controlled drugs need a second person to enter their own password. A prescriber cannot dispense their own controlled
prescription.

## 5. Inpatient stay (Built)

```mermaid
flowchart LR
  AD[Admit to a free bed] --> RO[Rounds: vitals, notes, orders]
  RO --> MAR[Nurse records doses]
  MAR --> RO
  RO --> TF[Transfer bed]
  TF --> RO
  RO --> DS[Discharge summary] --> DC[Discharge: bed to cleaning]
```

Discharge raises a draft bill for the nights not yet billed, at the rate of the ward occupied each midnight; an interim
bill can be raised during the stay.

**Staff time (built)**: HR sets shifts and holidays at `/roster`, publishes the week, decides leave at `/leave` and
records attendance at `/attendance`. Staff see their shifts, request leave and, under daily marking, mark themselves at
`/my-work`.

**Payroll (built)**: at `/payroll`, set pay components and each salary, start a month's pay run, check warnings, adjust,
recalculate, then finalise once the month has ended. Payslips appear on `/my-work` and print to PDF.

**Support services (built)**: vacated beds appear at `/housekeeping`; diets and meals at `/diet`; trips at `/ambulance`.

**Birth and death records (built)**: draft at `/records`, a second person verifies and registers, print from the list;
a correction is a new record.

## 6. Planned journeys

| Module | Journey | Screens *(proposed)* |
|---|---|---|
| Lab (built) | Order from visit or stay → collect and label sample → receive → enter result → validate → critical alert → report | `/lab` |
| Radiology (built) | Order → schedule → perform → report → sign | `/radiology` |
| Billing and insurance | Collect charges → apply package or discount → pre-authorisation → claim → settlement → reconcile; refunds | `/billing`, `/claims` |
| Emergency (built) | Quick registration (unknown patient allowed) → triage category → tracking board → treat → admit, discharge, transfer or death | `/emergency` |
| Operation theatre (built) | Request surgery → book theatre and team (clashes refused) → pre-op checklist → safety checklist → operation and anaesthesia notes → recovery → ward | `/theatre` |
| Blood bank (built) | Donor → donation → screening → components into stock → request → cross-match → issue → return or discard | `/blood-bank` |
| Offline | Work offline → outbox → sync → resolve conflicts ([OFFLINE_SYNC.md](OFFLINE_SYNC.md)) | `/sync` |
| Patient portal (built) | Reception gives a one-time code (or SMS code) → patient sets a password → appointments, reports, bills, consents | `/portal/` |

## 7. Public website (Built)

```mermaid
flowchart LR
  H[Home with call to action] --> SV[Services]
  H --> C[Contact or appointment request]
  SV --> C
  C -- invalid --> C
  C -- sent --> TY[Thank you]
  H --> PP[Privacy policy]
  H --> TM[Terms]
  X[Unknown address] --> NF[404 with link home]
```

On the first visit a cookie banner appears; optional scripts load only after consent. A request from the form is a lead
that reception confirms by phone; it never creates or reads a patient record by itself.

## 8. Behaviour on every screen (standard; partly built, see plans/stage-13-screen-quality.md)

| State | Behaviour |
|---|---|
| Loading | Placeholder in the shape of the content; submit buttons disabled and labelled while working |
| Empty | Says there is nothing yet and offers the next action |
| Field error | Message beside the field, focus moves to the first error, typed values kept |
| Server error | Plain message with the request ID; retry where safe |
| No permission | Screen hidden; direct address returns home |
| Unknown address | "Page not found" |
| Edited by someone else | Says so and offers to reload (`VERSION_CONFLICT`) |
