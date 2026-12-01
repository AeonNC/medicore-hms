# Deployment guide

How to run MediCore HMS on a hospital server. **This guide has not been followed on a real server.** The parts that were
run for real (backup, restore, the restricted database account, the load test) are recorded in
[operations/drills-2026-12-02.md](operations/drills-2026-12-02.md). Everything else is the intended setup; expect to adjust it
the first time, and write down what you changed.

## What runs where

| Part | What it is | Where |
|---|---|---|
| Database | PostgreSQL 18 | Its own machine or service, not exposed to the internet |
| API | `apps/backend` (Docker image from `apps/backend/Dockerfile`) | Port 8080 for the proxy only; health and metrics on 9090, private |
| Staff app | `apps/web`, built with `npm run build` into `apps/web/dist` | Static files behind the proxy |
| Patient portal | Inside the same build, at `/portal/` | Static files; give it its own domain (below) |
| Public website | `apps/site`, built with `node apps/site/build.mjs` into `apps/site/dist` | Static files behind the proxy |
| Reverse proxy | Caddy, nginx or similar | The only thing reachable from outside; does HTTPS |

## Three addresses, three jobs

| Address (example) | Serves | Passes to the API |
|---|---|---|
| `hms.hospital.example` | Staff app (`dist`) | `/api/*` |
| `portal.hospital.example` | Only `/portal/` and `/assets/` from the same `dist` | `/api/v1/portal/*` only |
| `www.hospital.example` | Public website (`apps/site/dist`) | `/api/v1/public/*` only |

**Never pass the whole API to the portal or the website address.** The staff address should be reachable only from the
hospital's network or a VPN where you can. An example for Caddy (untested):

```
hms.hospital.example {
  encode gzip
  handle /api/* { reverse_proxy api:8080 }
  handle { root * /srv/web ; try_files {path} /index.html ; file_server }
}
portal.hospital.example {
  encode gzip
  handle /api/v1/portal/* { reverse_proxy api:8080 }
  handle /portal/* { root * /srv/web ; try_files {path} /portal/index.html ; file_server }
  handle /assets/* { root * /srv/web ; file_server }
  redir / /portal/
}
www.hospital.example {
  encode gzip
  handle /api/v1/public/* { reverse_proxy api:8080 }
  handle { root * /srv/site ; file_server }
}
```

The API counts rate limits per client address from the proxy's `X-Forwarded-For` header, so the proxy must set it and the
API must be reachable only through the proxy. Otherwise anyone can pick their own address.

## First installation

1. **Server:** an encrypted disk or volume for the database and for backups. Time zone `Asia/Kolkata` (or set `HOSPITAL_TIMEZONE`).
2. **Database:** create `medicore_hms`. Use `DB_SSLMODE=verify-full` if the database is on another machine.
3. **Keys:** run `cd tools; uv run hms.py keygen`. Put `JWT_PRIVATE_KEY` and `PII_ENCRYPTION_KEY` in the server's environment.
   **Back `PII_ENCRYPTION_KEY` up separately from everything else: without it the encrypted patient data cannot be read.**
4. **Settings** (see `.env.example`), at least:

   | Setting | Value |
   |---|---|
   | `COOKIE_SECURE` | `true` |
   | `REQUIRE_2FA` | `true` |
   | `RESTRICT_DOCTORS` | `true` once every doctor login is linked to a staff record |
   | `DEMO_PAYMENTS` | `false`, always, where real bills are paid |
   | `PORTAL_SMS_SIGN_IN` | `false` until a real SMS account is connected |
   | `AUDIT_ANCHOR_FILE` | A path on **separate storage** (see Audit below) |
   | `HOSPITAL_TIMEZONE`, `MRN_PREFIX` | Yours |

5. **First start** as the database owner so the migrations run. Then create the first administrator
   (`uv run hms.py create-admin`). **Do not run `seed-demo`** on a real database: it creates a login for every role with
   throwaway passwords.
6. **Restricted database account:** run `tools/db-roles.sql` as the owner (change `CHANGE_ME` first), then run the API with
   `DB_USERNAME=medicore_app` and `DB_PASSWORD=...`, and `DB_MIGRATE_USER` and `DB_MIGRATE_PASSWORD` set to the owner. The
   application can then no longer change the database structure or rewrite the audit trail. **Run the script again after any
   upgrade that adds a schema** (the release notes should say; running it every time is safe).
7. **Website:** put the real details in `apps/site/site.config.json`, set `demo` to `false`, set `url`, run
   `python tools/site_images.py` for the icons if the name changed, then `node apps/site/build.mjs`. Have a lawyer check the
   privacy policy and terms first.
8. **Closed doors:** port 9090 (health and metrics) reachable only by your monitoring. The database port only by the API.

## Audit trail

- Rows are chained by hash and checked by `GET /api/v1/audit-logs/verify` (the Audit screen).
- Each night the newest chain position and hash are appended to `AUDIT_ANCHOR_FILE`. **That file must live where the database's
  administrator cannot quietly rewrite it:** another machine, an append-only share, or copied off each day. The check then
  catches rows rewritten after they were anchored even if the whole chain was recomputed. `POST /api/v1/audit-logs/anchor`
  writes one now.
- Look at the verify result regularly. A failing check is a security incident: start the breach register.

## Backups

- Nightly: `tools\backup.ps1 -OutDir <folder> -Passphrase <secret>` (Task Scheduler), or the same with `pg_dump -Fc` and `openssl`
  from cron on Linux. It keeps the newest 14, proves each can be read, and encrypts.
- **Copy the backups off the server** every day, and keep the passphrase and `PII_ENCRYPTION_KEY` in two different places, neither
  of them with the backups.
- **Restore drill** at least monthly, and after any change to backups: `tools\restore-drill.ps1`. Record the result like
  [operations/drills-2026-12-02.md](operations/drills-2026-12-02.md).
- To restore for real: stop the API, create an empty database, `pg_restore --no-owner -d <db> <file>`, run
  `tools/db-roles.sql`, start the API, check the audit chain.
- Target from the requirements: at most 24 hours lost (nightly backup) and back within 4 hours (**measure on a real-sized copy**).

## Monitoring

- Health: `http://<api>:9090/actuator/health/readiness` (use for the proxy and the service manager).
- Metrics: `http://<api>:9090/actuator/prometheus`. Alert on: API down, readiness failing, sustained 5xx, slow responses, database
  connections near the pool size (`DB_POOL_SIZE`, default 10), disk space on the database and backup volumes.
- Logs are JSON with a request id (`LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`). A person quoting the reference on an error screen
  can be found by that id. Logs hold no patient data; keep them for at least 90 days.
- Not watched by the system: failed backups, a failing audit check, overdue privacy requests and unnotified breaches (they
  show on the Privacy screen only). Add your own reminders.

## Upgrades and rollback

1. Take a backup and **run the restore drill on it**.
2. Build and start the new version. Migrations run forward only when the API starts, as the owner.
3. Run `tools/db-roles.sql`, check `/actuator/health`, sign in, open a patient, run the audit verify.
4. **Rollback:** migrations cannot be undone. Roll back by restoring the backup from step 1 and starting the previous version;
   anything entered since the backup is lost, so decide quickly and tell staff what to re-enter.

## Data kept and for how long

Deleted automatically every night (defaults for the data protection officer to confirm): website requests 180 days after being
handled, 365 days if never handled; recorded messages 365 days; portal sign-in codes 30 days. Clinical, billing and audit
records are not deleted. Settings: `WEBSITE_REQUEST_RETENTION_DAYS`, `MESSAGE_RETENTION_DAYS`.

## Before go-live

- [ ] Real hospital name, logo, address, phone numbers and opening hours in the website; privacy policy and terms checked by a lawyer
- [ ] Data protection officer named; retention periods, the 30-day request period and the 72-hour breach notice confirmed
- [ ] Clinician has reviewed the assumed medical rules (theatre checklist, blood bank, drug round times) and whether portal results need a delay
- [ ] Accountant has reviewed the pay calculation; real statutory deductions added if wanted
- [ ] Birth and death record fields checked against your state's forms
- [ ] `REQUIRE_2FA=true`; every privileged user has set up two-factor sign-in
- [ ] Backups copied off the server; restore drill done on the real server; `PII_ENCRYPTION_KEY` backed up elsewhere
- [ ] Restricted database account in use; audit anchor file on separate storage; first anchor written and verified
- [ ] Load test repeated on the real server with a real-sized database
- [ ] Demo accounts and demo data absent
- [ ] Only the three addresses above are reachable from outside, over HTTPS
