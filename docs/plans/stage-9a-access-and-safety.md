# Stage 9a: access limits and safety gaps

Stage 9 is split: **9a** doctor access limits, restricted content in older lists, allergy matching by generic name,
follow-up booking, duplicate blood donors; **9b** inpatient gaps (cancel a wrong admission, overdue doses, ward witness for
controlled drugs, nursing and intake/output notes).

## Decisions
- `RESTRICT_DOCTORS=true` limits a user with the doctor role to patients their department has seen: a visit, appointment,
  stay or operation by a doctor of the same department, or a referral to it. Off by default; turn on after every doctor's
  login is linked to a staff profile (an unlinked doctor can then open records only by break-glass). Holders of
  `patient.read.restricted` are not limited.
- Anyone else gets the existing break-glass route, so care is never blocked.
- Known limit: a doctor can create a relationship by registering an emergency arrival, admission or surgery under their
  own name. Those are audited, not prevented.
- Visit and admission lists withhold the complaint or reason from users who may not open the record.
- Allergy checks compare the drug and the allergy through the item master's generic names, at prescribing and on the ward.
  Drug classes and interactions still need a drug knowledge base.
- A finished visit can book its follow-up into the same doctor's slot (`POST /encounters/{id}/follow-up`).
- A donor with the same name and date of birth is flagged; a deferred one cannot be registered again.
