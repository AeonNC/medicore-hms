# Stage 5a: bed charges and refunds

Stage 5 is split: **5a** bed charges and refunds; **5b** packages, insurance pre-authorisation and claims, payment
matching; **5c** supplier returns and asset register.

## Decisions
- Each ward has a daily rate and GST rate, set by `tariff.manage` at that facility.
- One charge per night, by the hospital's calendar, at the ward the patient was in at midnight. A stay that starts and ends
  the same day is one night. The discharge day is not charged otherwise.
- Discharge raises a draft bill for the nights not yet billed. An interim bill can be raised for completed nights
  (`billing.create`).
- A night is billed once. If its bill is cancelled it can be billed again.
- Nights in a ward without a rate are not billed and are reported, so they can be billed after a rate is set.
- Refunds are append-only, need `billing.refund` (billing supervisor, super administrator), a reason, and never exceed
  what was paid less earlier refunds. A refund does not reopen the bill.
- The collections figure on the dashboard is payments less refunds.
- Pharmacy returns are refunded by the supervisor with this; they are not refunded automatically.
- Cashiers and billing supervisors can now view admissions (not the discharge summary).

## API
`PUT /org/wards/{id}/rate {dailyRate, gstRate}` · `POST /inpatient/admissions/{id}/charges` →
`{billId, nights, total, unpricedNights}` (409 `NOTHING_TO_BILL`) ·
`POST /bills/{id}/refunds {amount, mode, reference, reason}` (400 `REFUND_TOO_HIGH`)
