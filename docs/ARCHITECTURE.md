# Architecture

**Modular monolith.** One Spring Boot deployable; each top-level package under `com.medicore.hms` is a module.
`ArchitectureIT` runs Spring Modulith's `verify()`, so cyclic or illegal module dependencies fail the build.

| Module | Owns | Depends on |
|---|---|---|
| `platform` | BaseEntity (UUIDv7 ids, audit columns, version, soft delete), Problem Details errors, request IDs, `AuditSink` port, OpenAPI | — |
| `audit` | Append-only hash-chained `audit.audit_log`, sealer job, audit query and verify API | platform |
| `access` | Roles, permissions, scoped role grants, escalation guard | platform |
| `identity` | Users, login, JWT issuing, refresh-token rotation, security filter chain | platform, access |
| `organization` | Hospital, facility, department, wards, beds and bed status | platform |
| `patient` | Registry, identifiers, contacts, insurance, allergies, consent, documents, break-glass | platform |
| `workforce` | Staff and doctor profiles (`StaffDirectory` is its public API) | platform |
| `scheduling` | OPD timetables, slots, appointments, walk-ins, queue tokens; publishes `AppointmentEvents` | platform, patient, workforce |
| `clinical` | Encounters, triage, vitals, notes, ICD-10 diagnoses, prescriptions, referrals, follow-up | platform, patient, workforce, scheduling |
| `billing` | Tariffs, bills, GST, discounts, payments and receipts | platform, patient, workforce, scheduling |
| `inventory` | Item master, stores, suppliers, batches, stock, ledger, PO, GRN, transfers, wastage, alerts (`StockService` is the only writer) | platform, identity |
| `pharmacy` | Dispensing, substitutions, returns, controlled-drug register | platform, clinical, inventory, billing, patient, identity |
| `lab` | Test catalog, orders, samples, results, validation, critical alerts | platform, clinical, patient, billing |
| `radiology` | Imaging procedures, orders, reports, alerts; mock PACS behind `ImagingArchive` | platform, clinical, patient, billing |
| `insurance` | Claims from pre-authorisation to settlement | platform, billing, patient |
| `asset` | Asset register and its history | platform |
| `emergency` | Arrivals, triage, tracking board, outcomes | platform, clinical, inpatient, patient, workforce |
| `theatre` | Theatres, surgery booking, checklists, operation and anaesthesia notes | platform, clinical, patient, workforce, billing |
| `bloodbank` | Donors, donations, screening, stock, cross-match, issue and transfusion | platform, clinical, patient |
| `inpatient` | Admissions, bed stays, medication administration record, discharge summary | platform, patient, workforce, organization, clinical |
| `analytics` | Read-only dashboards (plain SQL across schemas; never writes) | — |

Planned modules (one per phase): emergency,
insurance, notification, documents, sync, integration, analytics.

**Rules**
- Modules reference each other's data by UUID and never share JPA relationships. Cross-module calls go through the public
  service in the module's root package, or later through events.
- Every `BaseEntity` insert, update or delete writes an audit row in the same transaction (`EntityAuditListener`).
- Business invariants live in Postgres (constraints, row locks). Caches are never the source of truth.
- Integrations (ABDM, FHIR, HL7, PACS, SMS, payments) will be ports with mock adapters by default. No external API keys are needed.
- Stock: every change goes through `StockService`, which locks the item's stock rows in the store, updates quantities and
  appends a ledger row in one transaction. Issues are FEFO and skip expired batches.
- An architecture test fails the build if two records share a name with different fields, because OpenAPI schema names
  (and the generated web types) are simple class names.
- Events: check-in publishes `AppointmentEvents.CheckedIn`; `clinical` opens the encounter and `billing` opens the draft
  consultation bill in the same transaction, so a check-in never leaves half its effects behind. Scheduling knows nothing
  about either module. Finishing a visit calls `SchedulingService.completeVisit`.

**Choices**
- *Spring Data JPA* over MyBatis: `@Version` gives optimistic locking (also the basis for offline conflict detection) and
  Spring auditing fills the audit columns. Report and audit queries use `JdbcClient` with plain SQL.
- *PostgreSQL 18* on the hospital's own server (locally: port 5433, database `medicore_hms`). Self-hosted, no cloud dependency.
- *Redis deferred* until a phase needs it (queue display fan-out, shared rate limits). Lockout counters are kept in the database.
- *Python* for tooling and browser E2E tests (`e2e/`, Playwright). The UI is React (Vite, TanStack Query, React Router,
  React Hook Form + Zod, Tailwind) in `apps/web`, with a small in-house component set in `src/ui.tsx`. API types are generated
  from OpenAPI (`npm run api:types`); offline (PWA) support arrives in Phase 7.
