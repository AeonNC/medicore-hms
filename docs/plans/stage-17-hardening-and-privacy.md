# Stage 17: hardening, privacy requests and operations

**Done when:** the audit trail has an outside anchor and a database account that cannot rewrite it, patient data requests and
breaches have a register, a backup has been restored and a load test recorded, and a deployment guide exists. Built without
a design review, at your request. Every legal number below is a **configurable default for your data protection officer to
confirm**; none is legal advice.

## 17a: hardening

| Item | What |
|---|---|
| Audit anchor | Once a day (and on demand) the newest audit chain position and hash are appended to a file **outside the database** (`AUDIT_ANCHOR_FILE`, on separate storage). The verify check also compares every anchor with the chain, so rows rewritten or removed later, even with the chain recomputed, are caught |
| Insert-only audit account | `tools/db-roles.sql` creates `medicore_app`: no schema changes, no deleting or updating audit rows, and no dropping the audit protections. Migrations keep running as the owner (`DB_MIGRATE_USER`). Sealing and verifying the chain run as the owner through two functions |
| Retention | A daily job deletes closed website requests after 180 days, used or expired portal codes after 30 days, and recorded messages after 365 days (`*_RETENTION_DAYS`) |

Not changed: rate limits stay in memory per instance (documented).

## 17b: privacy

- **Patient requests register:** a request to see, correct or erase data, withdraw consent, or a complaint. It is logged with
  a due date 30 days later (`PRIVACY_REQUEST_DAYS`), handled by hand and closed with a note.
- **Access:** one click builds the patient's data as a file (details, allergies, consents, appointments, signed reports,
  discharge summaries, bills, and the list of when and what kind of access happened, without staff names). Restricted
  records need break-glass. Every export is audited.
- **Correction** uses the existing patient screen; the request records that it was done.
- **Erasure:** medical records are kept (retention law is for the officer to confirm), so erasure means **restriction**: the
  record is restricted, portal access and stored messages for the patient are removed.
- **Breach register:** each incident records what happened, when it was found, what kinds of data, how many people, and
  whether it is contained. It moves reported, assessed, notified, closed. The Data Protection Board and the people affected
  must be told; the deadline is 72 hours from discovery by default (`BREACH_NOTICE_HOURS`) and the screen shows overdue ones.
  Closing needs both notices recorded or a written reason that none was needed. Telling people is done by hand.
- A new **Data protection officer** role, plus the super administrator, use all of this. It is hospital-wide.

## 17c: operations

- `tools/backup.ps1`: a dated compressed backup, checked by listing it, optionally encrypted with a passphrase.
- `tools/restore-drill.ps1`: restores the newest backup into a scratch database, compares row counts and re-checks the audit
  chain, times it. **Run for real; the result is recorded in `docs/operations/`.**
- `tools/load_test.py` with 100 users, and a bulk load of 500,000 patients into a scratch copy for the search timing. **Run
  for real on this computer and recorded with its limits.** A laptop is not the hospital's server.
- `docs/DEPLOYMENT.md`: servers, proxy, environment, accounts, backups, monitoring, upgrades, rollback, go-live checklist.
  **Not tested on a server.**

## Not included

Automatic breach messages, real erasure of medical records, a persistent rate limiter, tested deployment on a real server.

## What happened

Built and tested as designed. The load test first showed searches far outside the targets and led to a rewrite of name search
(see [operations/drills-2026-12-02.md](operations/drills-2026-12-02.md)); that also fixed typed `%` matching every patient. The
backup, restore drill and restricted-account run were done for real. Not done: the deployment guide on a real server.
