# Stage 5b: packages, insurance claims, payment matching

## Decisions
- **Package:** a fixed price covering listed tariffs. Applying it to a draft bill removes the covered quantities and adds
  one package line; anything else stays. A covered line with a discount is refused. Packages are hospital-wide
  (`tariff.manage`).
- **Claim:** `DRAFT → PREAUTH_REQUESTED → PREAUTH_APPROVED | PREAUTH_REJECTED`; `DRAFT | PREAUTH_APPROVED → SUBMITTED →
  APPROVED | REJECTED`; `APPROVED → SETTLED`.
  - The insurer must be one recorded on the patient.
  - Only finalised bills with a balance, of the same patient and facility, can be claimed; a bill is on one live claim.
  - Claimed amount = the bills' balances. Approval cannot exceed it.
  - Settlement records `INSURANCE` receipts, bill by bill, up to the approved amount. What is left is the patient's.
  - `INSURANCE` cannot be chosen when collecting or refunding by hand.
- **Payment matching:** non-cash receipts and refunds are matched to bank statement lines with the same reference and
  amount (refunds negative). Each entry is matched once.
- Not covered: sending anything to an insurer or TPA (stage 8 integrations), PM-JAY package codes, bank file import
  formats.

## Permissions
`insurance.read`, `insurance.manage`: cashier, billing supervisor (hospital administrator: read). `billing.reconcile`:
billing supervisor. Super administrator holds all.
