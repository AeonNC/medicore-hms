# Implementation plan

Build order and progress for everything in [technical-requirements.md](technical-requirements.md). Hours are rough
estimates of working time, not measurements, and exclude your own review and testing.

This is the master plan. Before a step is started, its detailed task plan (files, interfaces, tests) is written, so that it
reflects the code as it is then.

## How every step is done

1. Branch from `master`.
2. Detailed task plan for the step.
3. Failing test, code, passing test ([testing-guide.md](testing-guide.md)).
4. New migration `V<n>__<module>_<change>.sql`; never edit an applied one.
5. Backend module, then `npm run api:types`, then the screen.
6. Update [API.md](API.md), [DATA_MODEL.md](DATA_MODEL.md), [SECURITY.md](SECURITY.md) and this file.
7. Review, CI green, merge.

## Done

- [x] Phase 0: foundation
- [x] Phase 1: patients and reception
- [x] Phase 2: outpatient workflow
- [x] Phase 3: pharmacy and inventory
- [x] Phase 4: inpatient and nursing
- [x] Facility scoping on role grants and security review fixes
- [x] Record access check on patient history lists (step 1)
- [x] Password change, admin reset and two-factor sign-in (step 2)
- [x] Facility choice on new users; shared lists limited to hospital-wide staff (step 3)
- [x] Step 4: laboratory and radiology
- [x] Step 5a: bed charges and refunds.
- [x] Step 5b: packages, insurance claims, payment matching.
- [x] Step 5c: supplier returns and asset register (step 5 complete)
- [x] Step 6: emergency department
- [x] Step 7: operation theatre
- [x] Step 8: blood bank
- [x] Step 9a: doctor access limit, allergy generics, follow-up booking, duplicate donors.
- [x] Step 9b: inpatient gaps (step 9 complete)
- [x] Step 10a: shifts, roster, leave, attendance, staff self-service ([plan](plans/stage-10a-rosters-leave-attendance.md))
- [x] Step 10b: salaries, pay runs and payslips (step 10 complete; [plan](plans/stage-10b-payroll.md))
- [x] Step 11: ambulance, diet, housekeeping; step 12: birth and death records ([plan](plans/stage-11-12-support-and-records.md))
- [x] Step 13: screen quality and queue push ([plan](plans/stage-13-screen-quality.md))
- [x] Step 17: hardening, privacy requests, breach register, backup and load test ([plan](plans/stage-17-hardening-and-privacy.md), [drills](operations/drills-2026-12-02.md))
- [x] Step 16: stand-in connections and patient portal ([design](plans/stage-16-integrations-and-portal.md))
- [x] Step 14: public website with DEMO placeholders ([plan](plans/stage-14-public-website.md))
- [x] Design basics from step 13: text sizes, colours, tables and menu on phones and tablets

## To do, in order

| Step | Work | Hours | Done when |
|---|---|---|---|
| [x] 1 | Commit and merge the restricted-patient list access fix | 0.5 | On `master`, CI green |
| [x] 2 | Password change, admin reset, two-factor sign-in (`identity`) | 2–3 | All password and 2FA cases pass |
| [x] 3 | Users form facility picker; decide who edits shared masters | 1 | Facility admins no longer need the API |
| [x] 4 | Phase 5: lab and radiology (`lab`, `radiology`) | 4–6 | Order to signed PDF report in the browser |
| [x] 5 | Phase 6: billing and insurance, inpatient billing, pharmacy return refunds (`billing`, `insurance`), plus supplier returns and asset register | 6–9 | A stay is billed, claimed and reconciled |
| [x] 6 | Emergency department (`emergency`) | 3–5 | Arrival to outcome journey |
| [x] 7 | Operation theatre (`theatre`) | 3–5 | Clash-free booking through operation note |
| [x] 8 | Blood bank (`bloodbank`) | 3–4 | Donation to issue, safety rules enforced |
| [x] 9 | Clinical carried-forward items (below) | 6–9.5 | Each has a test |
| [x] 10 | Rosters, shifts and leave, then payroll (`workforce`, `payroll`) | 6–9 | Locked pay run with payslips |
| [x] 11 | Ambulance, diet, housekeeping | 3–5 | Discharge to free bed through housekeeping |
| [x] 12 | Birth and death records (`records`) | 1–2 | Numbered, printable record |
| [x] 13 | Staff app quality: design rules, 404, titles, loading and error states, phone and tablet layouts, lazy-loaded routes | 7–13 | Screen checklist passes |
| [x] 14 | Public website with all web items (`apps/site`) | 7–10 | Website checklist passes |
| [-] 15 | Phase 7: offline sync (**removed from scope** on 2026-12-03 at the owner's request; will not be built) | 6–10 | Conflict rules pass with the network cut |
| [x] 16 | Phase 8: integrations and patient portal | 6–12 | Mock adapters pass; portal journey works |
| [x] 17 | Phase 9: hardening and operations, data-principal requests, breach workflow | 6–9 | Restore drill and load test recorded; deployment guide written |
| [ ] 18 | Optional: RAG assistant over hospital policies | 6–10 | Answers cite sources; only if wanted |

**Design first:** the shared parts of step 13 (text sizes, colours, phone layout for tables and the menu) are done, so new
screens follow the design rules from the start. The rest of step 13 is still to do.

**Required total (steps 1–17): about 70–115 hours.** With step 18: about 75–125. At 3 hours a day, five days a week,
roughly 5–7 weeks.

### Carried-forward items and where they go

| Item | Step | Hours |
|---|---|---|
| Doctors limited to their own and their department's patients | 9 | 2–3 |
| Book a follow-up from the visit | 9 | 0.5–1 |
| Inpatient: cancel a wrong admission, overdue doses, ward controlled drugs, nursing and intake/output notes | 9 | 3–4 |
| Allergy and interaction matching by generic name (full checks need a drug knowledge base) | 9 | 0.5–1.5 |
| Queue display with server push | 13 | 1 |
| Supplier returns and asset register | 5 | 2 |
| Idempotency keys on creates | 15 | included |
| Data export and correction requests, breach workflow | 17 | 2–3 |

## Dependencies

- Step 5 comes before emergency, theatre and blood bank so their charges can be billed.
- Step 10 (payroll) needs rosters and leave, and confirmed statutory rules.
- Step 14 needs the hospital name, logo, domain and contact details; placeholders can be used until then.
- Step 16 real connections need ABDM, SMS and payment accounts, which can take weeks to obtain.
- The open decisions are listed in [technical-requirements.md](technical-requirements.md#6-decisions-still-needed).

## Risks

| Risk | Response |
|---|---|
| Scope is large for one builder | Finish and merge one step at a time; the system stays usable after each |
| Estimates are guesses | Revise this table after steps 2 and 4 with actual times |
| Medical, payroll and legal rules are assumed wrongly | Have a clinician, an accountant and a lawyer review before real use |
| Offline sync is the hardest part | Keep ids, versions and append-only history right in every new module |
