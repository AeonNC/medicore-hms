# MediCore HMS

A hospital information system built from scratch: one API, a staff web app, a patient portal and a public website, covering
the day-to-day work of a hospital from reception to discharge and payroll.

**Java 21 · Spring Boot 4 · PostgreSQL 18 · React + TypeScript · Python tooling** · about 200 integration tests

> **A demo, not production software.** Outside services (SMS, WhatsApp, payments, ABDM) are stand-ins, all data is made up,
> and medical, payroll and legal rules are assumed. Real use needs clinical, legal and accounting review first.
> Offline sync was planned and then removed from scope.

## Screenshots

Taken from the local demo with made-up data. Each screen is shown to the role that uses it.

| | |
|---|---|
| ![Home for a hospital administrator](docs/images/home.png) **Home:** menu follows the signed-in role | ![Bed board](docs/images/bed-board.png) **Bed board:** wards, beds and daily rates |
| ![Stock with expiry batches and a controlled drug](docs/images/stock.png) **Stock:** batches with expiry, reorder alerts, controlled drugs flagged | ![Laboratory orders](docs/images/lab.png) **Laboratory:** orders, samples and validated results |
| ![Audit log with hash-chain check](docs/images/audit-log.png) **Audit log:** append-only, hash-chained, verifiable | |

## What it covers

| Area | Includes |
|---|---|
| **Patients and OPD** | Registry with encrypted identifiers, consent and break-glass access; appointments and queues; triage, vitals, signed notes, ICD-10 diagnoses, prescriptions with allergy checks, referrals |
| **Pharmacy and stock** | Item master, batches with expiry, first-expiry-first-out ledger, purchase orders, receipts, transfers, wastage, dispensing and returns, witnessed controlled drugs |
| **Inpatient care** | Admission, bed board and transfers, medication chart with dose limits, rounds, discharge summary; controlled doses draw down ward stock |
| **Diagnostics and theatre** | Lab orders, samples, results and critical alerts; imaging reports; theatre booking, surgical checklists, operation notes |
| **Emergency and blood bank** | Arrivals, triage and tracking board; donors, screening, stock, cross-match, issue and transfusion |
| **Billing and insurance** | GST billing, packages, bed charges, refunds, insurance claims, payment matching |
| **Workforce** | Rosters, leave with carry-forward, attendance, payroll |
| **Support and records** | Housekeeping, diet, ambulance, birth and death records, asset register |
| **Public and patient-facing** | Public website with appointment requests, patient portal |
| **Security and operations** | Roles and permissions, append-only audit trail with hash anchoring, two-factor sign-in, privacy requests and breach register, backups with a restore drill, load test |

## Engineering highlights

- **Rules enforced on the server:** every endpoint must declare a permission (a test fails the build if one doesn't), and facility scoping is checked on every record.
- **Concurrency tested, not assumed:** tests fire simultaneous requests at the last unit of stock, the last dose of the day and the same appointment slot, and expect exactly one winner.
- **Audit you can verify:** the audit log is append-only, tamper-evident and written by a restricted database account.
- **Real database in tests:** the integration suite starts a throwaway PostgreSQL container, so migrations and constraints are exercised for real.
- **Honest limits:** known gaps are listed in [docs/ROADMAP.md](docs/ROADMAP.md).

More detail: [architecture](docs/ARCHITECTURE.md) · [data model](docs/DATA_MODEL.md) · [API](docs/API.md) · [security](docs/SECURITY.md) · [app flow](docs/app-flow.md) · [testing guide](docs/testing-guide.md) · [hosted demo setup](docs/HOSTED_DEMO.md)

## Layout

```
apps/backend/   Spring Boot API (modules: platform, identity, access, audit, organization, patient, workforce, scheduling, clinical, billing, inventory, pharmacy, inpatient and more)
apps/web/       React web app (staff consoles)
tools/          Python tooling (hms.py)
e2e/            Python Playwright browser tests
docs/           ARCHITECTURE, DATA_MODEL, API, SECURITY, ROADMAP, DEPLOYMENT
```

## Setup

The database is a local PostgreSQL 18 server (port 5433, database `medicore_hms`), inspected with pgAdmin.

1. Create the database once (pgAdmin → Query Tool on `postgres`): `CREATE DATABASE medicore_hms;`
   Then `copy .env.example .env` and set `DB_PASSWORD` to your local `postgres` password.
2. Generate the JWT signing key and the field-encryption key, and paste both printed lines into `.env`
   (back up `PII_ENCRYPTION_KEY`: encrypted patient data is unreadable without it):
   ```powershell
   cd tools; uv run hms.py keygen
   ```
3. Build and run the API. Flyway applies the migrations on startup. Running the jar (not `bootRun`) keeps Gradle free for tests:
   ```powershell
   cd apps/backend; ./gradlew bootJar; java -jar build/libs/backend-0.1.0.jar
   ```
   Swagger UI: http://localhost:8080/swagger-ui.html · health: http://localhost:9090/actuator/health
4. Create the first administrator, or load DEMO data: one `demo.<role>` user per role (passwords in `tools/.demo-credentials.txt`),
   doctors with OPD timetables, wards, a DEMO price list, `demo.doctor` linked to Dr Demo Sharma, and a central store and
   pharmacy with DEMO drugs (one controlled), consumables and opening stock.
   Load your licensed ICD-10 list with `uv run hms.py import-icd10 codes.csv` (columns `code,title`).
   ```powershell
   cd tools; uv run hms.py create-admin
   ```
   ```powershell
   cd tools; uv run hms.py seed-demo
   ```

5. Start the web app and open http://localhost:5173:
   ```powershell
   cd apps/web; npm install; npm run dev
   ```

Docker alternative to step 3: `docker compose up --build`.

**pgAdmin:** open the `medicore_hms` database on your local server (port 5433). Application tables are in the `org`, `iam`, `access` and `audit` schemas; Flyway history is in `flyway`.

## Tests

```powershell
cd apps/backend; ./gradlew test
```

Needs Docker running. Integration tests start a throwaway Postgres 18 container (Testcontainers) and never touch `medicore_hms`. They cover
login, refresh rotation and reuse detection, account lockout, RBAC denial and its audit row, privilege escalation, validation
errors, audit immutability and tamper detection, module boundaries, the rule that every endpoint declares a permission,
patient duplicates, encryption at rest, break-glass, and double booking (including 6 concurrent bookings of one slot).

Browser tests (API, web app and DEMO data must be running):

```powershell
cd e2e; uv run playwright install chromium; uv run pytest
```

Local toolchain on this machine: JDK at `D:\dev-cache\tools\jdk-21*` (set `JAVA_HOME`), Gradle cache at `GRADLE_USER_HOME=D:\dev-cache\gradle`.

## Public website

The website is static files built from `apps/site/site.config.json` (placeholders marked DEMO until you change them):

```powershell
node apps/site/build.mjs; node apps/site/serve.mjs
```

To publish it, set `demo` to `false`, set the web address (`url`, or the `SITE_URL` variable), rebuild, and serve
`apps/site/dist`. The web server must pass only `/api/v1/public/` to the API. Until then every page tells search engines
not to index it.

## Operations

Backup and restore: `tools\backup.ps1` and `tools\restore-drill.ps1`. Restricted database account: `tools/db-roles.sql`. Load test:
`tools/seed_load.py` (scratch database only) and `tools/load_test.py`. How to run it for real, and what is still untested:
[docs/DEPLOYMENT.md](docs/DEPLOYMENT.md). Results so far: [docs/operations](docs/operations/drills-2026-12-02.md).
