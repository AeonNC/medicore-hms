# Stage 5c: supplier returns and asset register

## Decisions
- A supplier return takes named batches out of one store (`purchase.manage` at that facility), through `StockService`, so
  controlled drugs still need authority and a witness.
- A batch received from a known supplier can only go back to that supplier.
- The return gets a number and records its value at purchase price, to check against the supplier's credit note. No credit
  note accounting.
- Asset register: tag number, category, location, purchase, warranty and next service date; an append-only history of
  service, repair, move and retirement. A retired asset is closed.
- Not covered: depreciation, service reminders by message.

## Permissions
`asset.read`: hospital administrator, store manager. `asset.manage`: store manager. Super administrator holds both.
