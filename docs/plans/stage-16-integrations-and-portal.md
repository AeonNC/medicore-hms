# Stage 16: integrations and patient portal (design)

Status: **approved and built 2026-12-02**. "Decided by you" marks your choices; everything else is a proposal.

## Intent

The hospital can connect to outside services without changing the rest of the system, and patients can see their own
appointments, reports, bills and consents. Done when the stand-in connections pass their tests and the portal journey
works.

## Decided by you

- Patients can get access **both** with a one-time code from the desk **and** with a code by SMS.
- Stage 15 (offline) is skipped for now.

## Approaches to portal sign-in

| Option | Trade-off |
|---|---|
| Desk code, then password | Identity checked in person; one visit needed |
| SMS code | No visit; needs a real SMS account, and shared family phones are a risk |
| **Both (chosen)** | Most convenient; two ways in to secure and test |

## 16a: connections

Each outside service is a small interface with a **stand-in** that records what it would have done. No accounts, keys or
network calls. Real connections are written later.

| Service | What triggers it | Stand-in |
|---|---|---|
| SMS, WhatsApp, email | Appointment booked; report ready; sign-in code | Message kept in a list staff can read |
| Payment gateway | Patient pays a bill in the portal | Demo payment page; signed, apply-once confirmation records the receipt |
| ABDM and FHIR | Staff export a patient's record | A FHIR R4 file; refused without the patient's ABDM consent |
| HL7 | A lab result is validated | An HL7 result message kept in the same list |

- Appointment and report messages go only with the patient's SMS and WhatsApp consent. A sign-in code is sent because the
  patient asked for it.
- Messages never contain results, diagnoses or drug names.
- **Sign-in codes are hidden in the staff list**, or staff could sign in as a patient. For a local demo only, a setting
  prints them to the server log.
- The demo payment page is refused unless a demo setting is on, so a live system cannot mark bills paid without money.

## 16b: patient portal

**Separation.** Its own pages, its own `/api/v1/portal` addresses and its own signing key. A patient's sign-in is rejected
by every staff address, and a staff sign-in by every portal address. No staff code is loaded in the portal.

**Getting access**

- *Desk code:* reception, after checking identity, issues a one-time code valid 48 hours. The patient enters their hospital
  number and the code, then sets a password of at least 10 characters.
- *SMS code:* the patient enters hospital number **and** phone number. If both match, a 6-digit code goes to the phone on
  file, valid 5 minutes. The answer on screen is the same whether or not they matched. Needing the hospital number limits
  the shared-phone risk but does not remove it. **Off by default** (`PORTAL_SMS_SIGN_IN`) until you have an SMS account.
- Five wrong tries lock the account for 15 minutes. A session lasts 30 minutes. Reception can switch access off.

**Who cannot have it:** restricted records, anyone under 18 (guardian access is not built), unidentified records and
people recorded as deceased. If a record becomes any of these, access stops at once.

**What a patient sees, their own only**

- Appointments: upcoming and past.
- Reports: validated lab results, signed imaging reports and signed discharge summaries. Nothing earlier. **A clinician
  should decide whether any results need a delay or a talk first.**
- Bills: finalised bills and receipts, and paying through the stand-in.
- Consents: see, give and withdraw.

Every view is recorded in the patient's access history.

## Tests that must pass

One patient never reads another's data; the two kinds of sign-in are rejected by each other's addresses; unvalidated or
unsigned results do not appear; a code works once and expires; wrong tries lock; excluded records are refused; the same
payment confirmation applied twice records one receipt; no consent, no message.

## Order and exclusions

16a first, then 16b. Not included: real connections, family or guardian access, booking or cancelling from the portal,
two-factor for patients, inbound HL7.
