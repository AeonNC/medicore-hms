# Stage 16: tasks

**Goal:** stand-in connections, then a patient portal. **Spec:** [stage-16-integrations-and-portal.md](stage-16-integrations-and-portal.md).

**Constraints:** new migrations from V35; no new libraries; no network calls; secrets and contacts encrypted at rest;
messages carry no results, diagnoses or drug names; demo payments and SMS sign-in are off by default.

**Review focus:** a patient token on a staff address and the reverse; one patient asking for another's record by id; the
same payment confirmation twice; a record that stops qualifying while signed in; sign-in codes visible to staff.

1. `ConnectionsIT` (failing first), then module `integration`: message outbox with stand-in gateway, notices on booking,
   lab validation and imaging sign-off (consent checked), HL7 result message, FHIR export, payment intents and signed
   webhook, `billing.receiveOnline` (payment mode `ONLINE`). Events: `AppointmentEvents.Booked`, `lab.ResultsValidated`,
   `radiology.ReportSigned`.
2. `PortalIT` and `PortalDefaultsIT` (failing first), then module `portal`: accounts and codes, its own security chain and
   signing key, own-record reads, consents, paying.
3. Screens: `portal.html` (own entry, own client), Portal access and FHIR export on the patient screen, Messages screen.
   Browser test of the portal journey.
4. Documents and full run.
