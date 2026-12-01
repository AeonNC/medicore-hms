# Security

**Authentication**
- Passwords hashed with Argon2id.
- Access JWT (RS256) lasts 10 minutes and carries the `roles` and `perms` claims. Permission changes take effect at the next refresh.
- Refresh tokens are random 256-bit values, stored as SHA-256 hashes and sent in an `HttpOnly; SameSite=Strict` cookie
  scoped to `/api/v1/auth`. Every refresh rotates the token. Replaying a spent token revokes the whole session family and is audited.
- Five failed logins lock the account for 15 minutes. Unknown users and wrong passwords return the same error with the same timing.
- Users change their own password (current password required, 12 characters or more); all other sessions end. A change or
  reset also drops a two-factor set-up that was started but not finished.
- Reset is by an administrator: a one-time temporary password. An administrator cannot reset themselves, anyone with
  privileged permissions they lack, or a user outside their facilities. A reset also unlocks the account and ends sessions.
- Two-factor sign-in is optional TOTP (RFC 6238); the secret is encrypted, each code works once, and 10 recovery codes are
  stored hashed. Wrong codes count toward lockout. Set `REQUIRE_2FA=true` in production to require it for privileged users.
- While a temporary password or required two-factor set-up is pending, the token carries no permissions, and a temporary
  password cannot witness a controlled drug.
- Limits: an access token already issued stays valid up to 10 minutes after a reset; an initial password chosen when the
  account is created is not forced to change; the controlled-drug witness needs only a password; whoever can reset a
  password can sign in as that user (audited as `PASSWORD_RESET`).
- In production, `JWT_PRIVATE_KEY` must be set. Without it the API uses an ephemeral key and all sessions end on restart.

**Authorization**
- Default deny: every endpoint declares a permission.
- Roles bundle permissions; grants can be scoped to a facility.
- No escalation: privileged permissions (`user.manage`, `role.assign`, `audit.read`, `patient.read.restricted`) can only be
  granted by someone who holds them. HR and admins can still create clinical accounts without having clinical access.
- Nobody can change their own roles, nor the roles of a user who holds privileged permissions they lack (no takeover or
  lock-out of more privileged administrators). Role changes are audited with the previous and new roles.
- Locked accounts get the same answer as a wrong password, so sign-in never reveals whether a username exists.
- Facility scoping: a role grant with a facility gives its permissions only there; a grant without one is hospital-wide.
  The token's `facilityLimits` claim lists the facilities for every permission not held hospital-wide, and each
  facility-bound resource is checked against it (403, audited). Lists filtered by patient or doctor return only permitted
  facilities. A controlled-drug witness needs the role at the store's facility. Role assignment is limited to the caller's
  facilities, both for the grants added and the grants removed. The audit log needs a hospital-wide grant.
- Deliberately hospital-wide, whatever the grant: the patient registry (one record per patient across facilities,
  including restricted-record permission and break-glass), the user list, and reading the shared masters (items,
  suppliers, tariffs, ICD-10). Changing items, suppliers or tariffs needs a hospital-wide grant. Review these before
  facilities that must not share them are added.
- Denied requests are audited (`ACCESS_DENIED`).

**Audit trail**
- `audit.audit_log` is written in the same transaction as the change it records.
- Triggers reject UPDATE, DELETE and TRUNCATE.
- A sealer links committed rows into a SHA-256 chain every 5 seconds; `GET /audit-logs/verify` re-computes it.
- Limits:
  - Rows can only be detected as tampered once they are sealed.
  - A database owner can drop the triggers. **Built in stage 17:** in production the API connects as `medicore_app`
    (`tools/db-roles.sql`), which can only add and read audit rows, and the newest chain hash is appended each night to a
    file on separate storage (`AUDIT_ANCHOR_FILE`) and compared by the verify check. Both only help if they are set up:
    see [DEPLOYMENT.md](DEPLOYMENT.md). Development still connects as the owner.

**Data protection**
- Self-hosted PostgreSQL: data stays on the hospital's own servers. Local development connects without TLS; production must use
  `DB_SSLMODE=verify-full`, an encrypted data volume and encrypted backups.
- Logs hold request IDs and staff IDs only. Exception messages are not logged, because they can carry data values.
- Field encryption: mobile, e-mail, identifiers, contact phones and policy numbers are AES-256-GCM encrypted with keys derived
  from `PII_ENCRYPTION_KEY`. **Back that key up separately: without it the data cannot be read.** Exact search uses HMAC blind indexes.
- Aadhaar: only the last 4 digits can be stored; full numbers are rejected. Identifiers and policy numbers are shown masked.
- Every patient open, search, update and document download is audited with `patient_id` (who saw whose record).
- Restricted records need `patient.read.restricted` or break-glass (`patient.breakglass`, doctors and nurses only): a reason code plus text, 60-minute access, audited as
  `BREAK_GLASS`. Auditors can review these entries in the audit log.
- Patient search uses POST bodies, so names and numbers never appear in URLs or access logs.
- Clinical integrity: only `diagnosis.write` (doctors) can code diagnoses; pharmacists, receptionists and cashiers cannot.
  Signed notes are immutable and changed only by signed amendments; diagnoses are never deleted. Every encounter read and
  write is audited against the patient and respects restricted records and break-glass. Listing one patient's visits, bills or stays by
  `patientId` is checked the same way (cashiers cannot break glass, so a restricted patient's bills are found through the
  day's bill list). Day and ward lists still show restricted patients' names to staff of that facility.
- Prescribing a drug that matches a recorded drug allergy needs a written clinical reason, audited as `ALLERGY_OVERRIDE`.
- Refunds need `billing.refund` and a reason, are append-only and audited, and never exceed what was paid.
- An insurer's share is never refunded to the patient. Recording an insurer's payment needs `insurance.settle`
  (billing supervisor), not just the right to raise claims.
- Insurance claims are facility-checked and audited against the patient. `INSURANCE` receipts come only from settling a
  claim. Nothing is transmitted to insurers.
- Money: discounts need `billing.discount` and a reason, payments are append-only receipts, and only unpaid bills can be cancelled.
- Controlled drugs (NDPS / Schedule X): every movement out of stock (and every return) needs `controlled.dispense` and a
  witness who re-enters their own password, holds `controlled.witness`, and is a different person. Failed witness attempts
  are audited and count towards that account's lockout (checked in a separate transaction so they are never rolled back).
  A prescriber cannot dispense their own controlled prescription. The register is the append-only stock ledger.
- Stock integrity: quantities can never go negative (CHECK plus row locks); the ledger rejects updates and deletes.

**DPDP Act**: registration records which privacy-notice version was explained (treatment is a legitimate use). Optional
purposes (ABDM sharing, research, SMS/WhatsApp, teleconsultation) have explicit consent with evidence and withdrawal.
Still to come: data-principal requests (export, correction, erasure as restriction where medical-record retention applies)
and the breach workflow.
This is a design mapping, not legal advice; it needs review by the hospital's DPO.

**Laboratory**: every order read and step is facility-checked and audited against the patient. Unvalidated values are
shown only to holders of `lab.result` or `lab.validate`; critical values appear in the alert list at once. Results are
corrected by new rows with a reason. Limits: lab staff cannot process a restricted patient's sample (they cannot break
glass); the same person may enter and validate a result; alerts are shown on screen only (no SMS or push).

**Radiology**: the same rules as the laboratory. Draft reports are shown only to holders of `rad.report`. The image
archive is a mock: no images are stored.

**Restricted patients in lab and radiology lists**: worklists and critical-alert lists still show the entry (with the
name hidden) but replace the test, result or finding with "Restricted" for users who may not open the record.

**Emergency**: registering an arrival is never blocked by a restricted record; the board then hides the name and
complaint, and opening the record needs access or break-glass. Matching an unidentified patient needs access to both
records, and a match to a restricted record makes the emergency record restricted too. It copies allergies only; the
two records are not merged, so history on the earlier record is not shown on the emergency one.

**Operation theatre**: facility-checked and audited against the patient. The start of an operation needs the pre-operative,
sign-in and time-out checklists; finishing needs sign-out and both notes. Notes cannot be edited. The checklist wording
needs clinical review.

**Blood bank**: a unit is issued only after screening, in date, group-compatible and cross-matched for that request in the
last 72 hours; these are checked on the server and a unit cannot be out twice. Requests are facility-checked and audited
against the patient. Donor records, which carry screening history, need `bb.donor`. Limits: the medical rules need review
by a blood bank medical officer; there is no emergency release of uncross-matched blood; blood bank staff cannot process a
restricted patient's request (they cannot break glass); one person may collect, screen and issue; a deferred donor can be
registered again, as donors are not matched for duplicates.

**Doctor access limit** (`RESTRICT_DOCTORS=true`, off by default): a user with the doctor role opens only patients their
department has seen, booked, admitted or operated on, or that were referred to it; otherwise break-glass. Link every
doctor login to a staff profile before turning it on. A doctor can create such a tie by registering an emergency arrival,
admission or surgery under their own name; this is audited, not prevented. Day lists still show names; the visit and
admission lists withhold the complaint or reason from users who may not open the record.

**Allergy matching** compares the drug and the allergy through the item master's generic names. Drug classes and
interactions are not checked.

**Inpatient care**: admissions are checked against their facility and the patient record (restricted records,
break-glass, access audit). The discharge summary is shown only to holders of `encounter.read`. A dose cannot be charted
as given beyond the ordered frequency, after the course ends, for a cancelled order, or against a drug allergy recorded
after prescribing; the record is append-only. Giving a controlled drug on the ward needs a second person with `controlled.witness`; ward stock is not
decremented. Overdue-dose times are assumed and need nursing confirmation. A mistaken admission can be cancelled only
while nothing is recorded on it.

**Roster, leave and attendance**: every change is checked against the staff member's facility. Nobody decides their own
leave, cancels their own approved leave, marks their own attendance from the HR screen or changes their own work details.
Self-service takes the staff member from the session only and refuses while sign-in set-up is pending. Limits: marking
yourself present from a browser does not prove you were at work; someone with `staff.manage` can change which login a
staff record is linked to, which the own-record checks depend on; a staff member who moves facility is counted wholly at
the new one.

**Payroll**: `payroll.manage` and `payroll.finalise` are privileged, so only holders can grant them, administrators
without them cannot reset those users' sign-in, and two-factor sign-in applies when `REQUIRE_2FA=true`. Nobody sets their
own salary or changes their own payslip. Staff see only their own finalised payslips. Salary figures are not written to
logs or the audit trail. A finalised run is closed by database triggers; the table owner could still drop them, as the
application currently connects as owner. Limits: one HR manager can both prepare and finalise a run; `staff.manage` plus
`payroll.manage` allows a staff record with no real person behind it, so reconcile the payroll against staff; no statutory
deductions are calculated.

**Support services**: each is checked against the facility. Housekeeping sees only ward and bed. The meal list withholds
instructions and food allergies for restricted records (the diet type stays, so the patient is fed safely). Ambulance
caller phone and pickup address are encrypted at rest; trips are not linked to patient records. Limit: ambulance trips
have no retention rule yet.

**Birth and death records**: a second person registers; registered entries cannot change or be deleted (triggers; the
table owner could still drop them). Linking or opening a restricted patient's record needs break-glass, and lists withhold
its details. Limits: an unlinked record is visible to anyone with records rights at the facility; a wrong "deceased"
discharge or emergency outcome blocks booking and cannot be undone in the app.

**Screens**: browser titles come from the address, so patient names do not enter browser history; the staff app is marked
`noindex`. The queue stream carries no patient data; permissions are checked when it opens, at most five minutes apart.
It is held in memory, so with more than one application instance the one-minute poll is what keeps screens right.

**Public website**: two endpoints accept data without sign-in. Both bound every value and are rate limited per address
and, for requests, overall; the limits are in memory and per instance, and rely on a trusted proxy setting the client
address. A hidden field drops simple robots; there is no CAPTCHA, so a determined sender can still fill the daily quota.
Phone and message are encrypted; the name is not. Nothing deletes old requests yet. In production publish only
`/api/v1/public/**` on the website's domain, never the rest of the API.

**Patient portal**: tokens use a different signature and key from staff tokens, on a separate security chain, so each kind is
refused where the other belongs. The patient is always the one in the token; no portal address takes a patient id.
Eligibility (not restricted, 18 or over, identified, not deceased, switched on) is checked at sign-in and on every request.
Codes are stored as hashes, work once, and expire (48 hours desk, 5 minutes SMS); five failures lock the account for 15
minutes; one message for every failure. SMS sign-in is off by default; with it on, anyone who holds both the hospital
number and the phone number on file, or the phone itself, can sign in, so shared phones are a risk. Sign-in codes are
encrypted in the message list and hidden from staff, but someone with direct database and key access could read them.
Sessions last 30 minutes with no refresh. Results appear as soon as validated or signed; clinical review of that is open.
Limits: rate limits are in memory per instance; there is no two-factor for patients; no guardian access for under-18s.

**Outside services**: all are stand-ins that record messages. Notices go only to patients who agreed and never carry
results, diagnoses or medicines. The demonstration payment page is off unless `DEMO_PAYMENTS=true`; never turn it on where
real bills are paid. Gateway confirmations must be signed, and money that cannot be applied to its bill is kept as REVIEW.

**Hardening and privacy (stage 17)**: the restricted database account was proved by running the whole browser suite through
it. A data protection officer (hospital-wide) logs patients' requests with a 30-day due date, can download a patient's own
data (restricted records need break-glass; staff names are left out of the access list) and apply "erasure as restriction"
(record restricted, portal access and recorded messages removed; medical records are kept, which is for the officer and a
lawyer to confirm). The breach register tracks assessment, notice to the Board and the people affected (72 hours from
discovery by default) and flags overdue ones; telling people is done by hand. Nightly retention deletes old website requests,
messages and portal codes. Limits: nothing sends reminders about overdue requests or breaches; the anchor file is only as
safe as where it is kept; many sign-ins at once on one account can collide (409) and succeed on retry.
