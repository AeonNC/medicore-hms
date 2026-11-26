# Offline sync (built in Phase 7; foundations already in place)

**Already in Phase 0**
- Client-generated UUIDv7 ids are final ids, so queued records reference each other without remapping.
- `version` on every entity gives conflict detection.
- The append-only audit trail and soft deletes preserve history.

**Design**
- Browser PWA with an AES-GCM encrypted IndexedDB, unlocked with an offline PIN. The cache holds a role-scoped working set,
  not the whole hospital. Revoked devices are wiped.
- Outbox record: `clientOpId, entityType, entityId, opType, payload, baseVersion, dependsOn[], userId, facilityId, deviceId,
  recordedAt, status (pending|syncing|synced|retrying|failed|conflict), attempts, nextAttemptAt`.
- `POST /sync/push` sends ordered batches. Each operation is idempotent by `clientOpId`, validated and authorized again on
  the server, and returns `APPLIED`, `CONFLICT`, `REJECTED` or `RETRY`.
- `GET /sync/pull?cursor=` reads a server change log.
- Retries use exponential backoff with full jitter. Device clocks are never trusted for ordering.

**Conflict rules** (never a blanket last-write-wins)

| Entity | Rule |
|---|---|
| Patient registration | Possible duplicate → registrar merges or keeps separate |
| Demographics | Field-level merge; the same field changed on both sides → conflict |
| Appointment slot | Server decides; slot already taken → offer next slot, overbook (with permission) or waitlist |
| Notes, vitals, medication administration | Append-only and always accepted (they happened); a duplicate dose raises a safety alert |
| Dispense | Accepted; a stock shortfall or a second dispense raises a reconciliation conflict. Controlled drugs are online only |
| Bed assignment | Offline creates a request only; bed occupied → choose another bed |
| Bills | Provisional; GST invoice number assigned on sync; card/UPI payments online only |
