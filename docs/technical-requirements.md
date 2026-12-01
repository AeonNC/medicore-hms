# Technical requirements

What MediCore HMS must do and what it runs on. **Built** means it is in the code today; **Planned** means agreed scope that
is not written yet. Values marked *(proposed)* have not been confirmed by the owner. Screens and journeys are in
[app-flow.md](app-flow.md), build order in [implementation.md](implementation.md), tests in [testing-guide.md](testing-guide.md).

## 1. Product

A hospital information system for hospitals in India, hosted on the hospital's own servers, able to keep working when the
network is down (Planned), with a public hospital website (Planned).

**Users** (roles already seeded): super administrator, hospital administrator, HR manager, auditor, receptionist, doctor,
nurse, lab technician, pathologist, radiology technician, radiologist, pharmacist, cashier, billing supervisor, store
manager. Planned additions *(proposed)*: emergency staff use the doctor and nurse roles; new roles for OT coordinator,
blood bank technician, payroll officer, ambulance coordinator, dietitian and housekeeping supervisor. Patients get access
only through the patient portal (Phase 8).

## 2. Technology

| Layer | Choice |
|---|---|
| API | Java 21, Spring Boot 4.2, Spring Security (JWT), Spring Data JPA, springdoc OpenAPI |
| Database | PostgreSQL 18 (local: port 5433, `medicore_hms`), Flyway migrations |
| Web app | React 19, TypeScript, Vite 8, React Router, TanStack Query, React Hook Form with Zod, Tailwind 4 |
| Tooling and browser tests | Python 3.12+ with `uv`, pytest, Playwright |
| Tests | JUnit with Testcontainers, Spring Modulith architecture check |
| CI | GitHub Actions |
| Packaging | Runnable jar; Docker Compose for the API |

Architecture rules are in [ARCHITECTURE.md](ARCHITECTURE.md): a modular monolith, modules reference each other by UUID,
every endpoint declares a permission, and business rules that must never break are enforced in the database.

## 3. Functional requirements

### Built (Phases 0–4)

| Area | Requirement |
|---|---|
| Access | Sign in and out, rotating refresh tokens, account lockout, roles and permissions, facility scoping, audit trail with tamper check |
| Patients | Registry, duplicate detection, identifiers, insurance, allergies, consent, documents, restricted records with break-glass |
| OPD | Timetables, appointments, walk-ins, queue tokens, triage, vitals, signed notes, ICD-10, prescriptions, referrals |
| Billing (OPD and pharmacy) | Tariffs, GST, discounts with reason, payments, receipts |
| Pharmacy and inventory | Items, batches and expiry, FEFO ledger, purchase orders, goods receipt, transfers, wastage, dispensing, returns, controlled drugs with witness |
| Inpatient | Admission, bed transfers, medication record, ward rounds, discharge summary |

### Planned: roadmap phases

| ID | Requirement |
|---|---|
| LAB (built) | Test catalog, orders, barcoded samples, result entry and validation, critical alerts, PDF reports |
| RAD (built) | Imaging orders, reports, mock PACS |
| BIL (built) | Packages, refunds, TPA claims, reconciliation, inpatient bed-day and ward billing |
| OFF | Installable web app, encrypted local store, outbox, conflict screens ([OFFLINE_SYNC.md](OFFLINE_SYNC.md)) |
| INT (built as stand-ins) | SMS, WhatsApp, e-mail notices, payment gateway, FHIR export for ABDM, HL7 result message; each records what it would send, real connections come later |
| PORTAL (built) | Patients sign in with a desk code or an SMS code and see their own appointments, signed reports, bills and consents; their own tokens and addresses |
| OPS (built; not yet run on a server) | Insert-only database account for audit, audit hash anchor, backups with restore drill, load test, deployment guide, nightly retention |

### Planned: added modules

| ID | Requirement |
|---|---|
| SEC-PW (built) | A user changes their own password (current password required); other sessions end |
| SEC-RESET (built) | An administrator issues a one-time temporary password that must be changed at next sign-in *(proposed: no e-mail link, since no mail server exists yet)* |
| SEC-2FA (built) | Time-based one-time codes from an authenticator app, single-use recovery codes, admin reset of a lost device; mandatory for privileged roles when `REQUIRE_2FA=true` (off by default) |
| ER (built) | Emergency registration including unidentified patients, triage categories, tracking board, treatment record, admit / discharge / transfer / death outcomes |
| OT (built) | Theatres, surgery booking with clash prevention for theatre and surgeon, pre-operative checklist, surgical safety checklist, anaesthesia and operation notes |
| BB (built) | Donor register, donation, screening results, component inventory with expiry, request, cross-match, issue and return; unscreened or expired units can never be issued |
| PAY (built) | Salary structures, attendance and leave input, monthly pay run, payslips, locking of a finalised run. Statutory deductions (PF, ESI, professional tax, TDS) need confirmed rules from an accountant |
| AMB (built) | Vehicles, requests, dispatch and trip status |
| DIET (built) | Diet orders for inpatients, meal list per ward |
| HK (built) | Cleaning tasks raised on discharge or transfer; completing one frees the bed |
| VR (built) | Birth and death records with the fields needed for registration, sequential numbering, printable certificate draft; entries are corrected, never deleted |

### Public website (built, with DEMO placeholders)

A separate public site, so that search engines and social previews work and no staff code or patient data is exposed.
Static pages in `apps/site`.

| ID | Requirement |
|---|---|
| WEB-1 | Home, services, contact / appointment request, thank-you, privacy policy, terms, custom 404 |
| WEB-2 | Primary call to action visible without scrolling on a 360 × 640 screen; sticky call-to-action button on mobile |
| WEB-3 | A unique title and meta description per page; Open Graph image (1200 × 630) |
| WEB-4 | Favicon set (SVG, 32 px ICO, 180 px touch icon, 192 and 512 px icons), `robots.txt`, `sitemap.xml` |
| WEB-5 | Alt text on every meaningful image; empty `alt` on decorative ones |
| WEB-6 | Works at 360, 768, 1024 and 1440 px with no sideways scrolling |
| WEB-7 | Cookie banner that loads nothing optional until the visitor agrees; refusing is as easy as accepting |
| WEB-8 | Analytics on public pages only, never in the staff app; no names, phone numbers or free text in events |
| WEB-9 | The appointment request form validates input, resists spam and records consent to be contacted |

### Staff app quality (built)

| ID | Requirement |
|---|---|
| UI-1 | Every data view has loading, empty and error states |
| UI-2 | Every form shows field errors next to the field and keeps what was typed after a failed submit |
| UI-3 | Unknown addresses show a "page not found" screen (today they redirect home) |
| UI-4 | Every screen is usable on a 360 px phone and a tablet |
| UI-5 | Each screen sets a browser title; the staff app is marked `noindex` |

### Design rules (staff app and public website)

| ID | Rule |
|---|---|
| DS-1 | Clean and simple: flat white surfaces, thin borders, plenty of space, one primary action per screen |
| DS-2 | No purple, no glows, no gradients |
| DS-3 | No glass effects: no blur or see-through panels |
| DS-4 | No shiny words: no gradient, glowing or animated text, and no marketing buzzwords |
| DS-5 | One set of text sizes: 14 px small, 16 px body and form fields, 20 px section heading, 24 px page title, 36 px for large figures (queue token, dashboard). Nothing else |
| DS-6 | One set of colours, defined once as theme tokens: neutral greys, one blue for actions and links, and red, amber and green only for status. Status is never shown by colour alone |
| DS-7 | Every word easy to read: plain everyday language, medical terms only where staff use them, contrast of at least 4.5:1, nothing smaller than 14 px |
| DS-8 | Fits desktop, tablet and phone: usable from 360 px up with no sideways scrolling, tables become stacked rows on phones, touch targets at least 44 px |

Text sizes and colours are defined in `apps/web/src/index.css`, which clears Tailwind's defaults, so an off-list class does
nothing. Tables stack into rows when narrow and the menu collapses below 1024 px. `e2e/test_layout.py` checks sizes and
sideways scrolling, and `e2e/test_screens.py` touch size, contrast and raw codes, on the main list screens. Not checked:
detail screens, keyboard-only use and screen readers.

### Optional, last: RAG assistant

Answers staff questions from the hospital's own policies and manuals, with the source shown, and says when it does not
know. No patient records. The model runs on hospital hardware, or an external service only with written approval. Whether
this is wanted at all is still to be decided.

## 4. Non-functional requirements

| Area | Requirement |
|---|---|
| Security | See [SECURITY.md](SECURITY.md). Default deny, audited access to patient records, encrypted identifiers, no personal data in URLs or logs |
| Privacy | DPDP Act: notice version, purpose consent, data export, correction and erasure requests and a breach register (built). Needs review by the hospital's data protection officer |
| Integrity | Clinical, stock, money and audit history is append-only or amended, never overwritten |
| Performance *(proposed)* | 95% of API calls under 500 ms with 100 concurrent users; patient search under 1 s with 500,000 patients |
| Availability *(proposed)* | Nightly backup, at most 24 h of data loss, restore within 4 h |
| Browsers *(proposed)* | Current and previous version of Chrome, Edge, Firefox and Safari |
| Accessibility *(proposed)* | WCAG 2.2 AA: keyboard use, visible focus, labelled fields, sufficient contrast |
| Time and money | Hospital time zone `Asia/Kolkata`; amounts in INR |

## 5. Environments

| Environment | Notes |
|---|---|
| Local | API 8080, health and metrics 9090, web 5173, PostgreSQL 5433 |
| CI | Throwaway database and keys |
| Production (not set up) | HTTPS, `COOKIE_SECURE=true`, `DB_SSLMODE=verify-full`, `JWT_PRIVATE_KEY` set, encrypted disk and backups, port 9090 private, `PII_ENCRYPTION_KEY` backed up separately |

## 6. Decisions still needed

| # | Question | Default used until answered |
|---|---|---|
| 1 | Hospital name, logo, colours, domain and contact details for the public site | Placeholders marked DEMO |
| 2 | Password reset by administrator or by e-mail? | Administrator |
| 3 | Which statutory payroll deductions and which state's rules? | Configurable components, no built-in statutory calculation |
| 4 | Which analytics tool? | Self-hosted, cookie-free |
| 5 | Real ABDM, SMS and payment accounts, or mocks only? | Mocks |
| 6 | Build the RAG assistant? | Not until everything else is done |
