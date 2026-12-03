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
| 5 | Lab and radiology: catalog, samples (barcode), results and validation, critical alerts, PDF reports, mock PACS | **Done** |
| 6 | Billing and insurance: packages, discounts, GST, refunds, TPA claims, reconciliation | **Done** |
| 7 | Offline sync: PWA, encrypted store, outbox, conflicts UI | **Removed from scope** (2026-12-03) |
| 8 | Integrations and patient portal: ABDM/FHIR, HL7, SMS/WhatsApp/email, payments (stand-ins and portal built) | |
| 9 | Analytics, insert-only DB role, audit anchoring, backups and restore drill, load test, deployment guide | |

**Carried forward:**
- New facility-bound endpoints must call `FacilityScope`.
- Drug-allergy and substitution matching by generic name; drug classes and interaction checks need a drug knowledge base.
- Refunds for pharmacy returns (Phase 6); (supplier returns and the asset register are built).
- Idempotency keys on creates: not built; they were only needed by offline sync, which is out of scope.
- Doctor access limit is built; turn on with `RESTRICT_DOCTORS=true` once doctor logins are linked to staff profiles.
- Rooms are a label on the bed for now.
- Leave: unused days carry forward up to a limit set per leave type (built; waiting requests count as used, and someone who joined after last year began carries nothing); there is no monthly accrual, overtime or shift swapping.
- Inpatient billing covers bed nights only; other ward charges are added to a bill by hand from the tariff.
- Inpatient: a controlled dose given on the ward takes one unit from the ward store that holds that drug (built); wards that never held it are not tracked, and the unit is one per dose whatever the dose size.
- Ward stock for controlled doses is matched by drug name within the facility, not tied to the patient's ward: stores have no ward link. Add one, and match on item id, before real use.
