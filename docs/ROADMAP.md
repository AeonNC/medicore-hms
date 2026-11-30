# Roadmap

Added scope (emergency, theatre, blood bank, payroll, public website and more) and the current build order are in
[implementation.md](implementation.md).

| Phase | Scope | Status |
|---|---|---|
| 0 | Foundation: auth, RBAC, audit, organization, OpenAPI, web shell, admin console, CI, E2E | **Done** |
| 1 | Patients (identifiers, contacts, insurance, allergies, consent, documents), staff, wards/beds, appointments, queue tokens, break-glass, reception console | **Done** |
| 2 | OPD: visit, triage and vitals, consultation, ICD-10 diagnosis, prescription, referral, OPD bill, dashboards | **Done** |
| 3 | Pharmacy and inventory: drug master, batches, stock ledger, dispense, returns, PO/GRN, transfers, wastage, alerts, controlled drugs | **Done** |
| 4 | IPD and nursing: admission, bed board, transfers, MAR, rounds, discharge summary | **Done** |
| 5 | Lab and radiology: catalog, samples (barcode), results and validation, critical alerts, PDF reports, mock PACS | Next |
| 6 | Billing and insurance: packages, discounts, GST, refunds, TPA claims, reconciliation | |
| 7 | Offline sync: PWA, encrypted store, outbox, conflicts UI | |
| 8 | Integrations and patient portal: ABDM/FHIR, HL7, SMS/WhatsApp/email, payments | |
| 9 | Analytics, insert-only DB role, audit anchoring, backups and restore drill, load test, deployment guide | |

**Carried forward:**
- Facility scoping follow-ups: the web Users form cannot pick a facility (facility-limited administrators must use the API);
  decide whether masters (items, suppliers, tariffs) should need a hospital-wide grant. New facility-bound endpoints must
  call `FacilityScope`.
- Drug-allergy and substitution matching by generic name; drug classes and interaction checks need a drug knowledge base.
- Refunds for pharmacy returns (Phase 6); supplier returns; asset register.
- Web bundle is ~500 kB: split routes by console with lazy loading.
- Idempotency keys on creates (needed by offline sync; Phase 7 at the latest).
- Care-relationship access checks (doctors limited to their own and their department's patients); restricted records
  and break-glass already work.
- Booking a follow-up appointment straight from the visit's follow-up date.
- Rosters, shifts and leave (HR); rooms are a label on the bed for now.
- Data-principal requests (export, correction) and the breach workflow.
- Queue display screen with server push (it polls every 10 seconds today).
- **Inpatient billing is not built:** bed days and ward charges are never billed. Needed before real use (Phase 6).
- Inpatient gaps: cancelling an admission made by mistake (today it takes a discharge); dose times and overdue-dose
  worklist; witness and stock link when a controlled drug is given on the ward; nursing notes and intake/output charts.
