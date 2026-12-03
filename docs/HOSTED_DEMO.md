# Hosted demo: Vercel for the screens, Render for the API

A copy of the system on the internet with **demo data only**, for debugging and for security testing by people you have authorised.
**It has not been deployed yet**: these steps are written from the settings in this repository and from Render's and Vercel's
documentation, and may need small corrections the first time. Do not put real patient data on it. For a real hospital use
[DEPLOYMENT.md](DEPLOYMENT.md).

## How the pieces fit

| Part | Host | Settings file |
|---|---|---|
| Staff app, and the patient portal at `/portal/` | Vercel project 1 (root `apps/web`) | `apps/web/vercel.json` |
| Public website | Vercel project 2 (root `apps/site`) | `apps/site/vercel.json` |
| API and database | Render (Docker service and PostgreSQL 18) | `render.yaml` |

The Vercel projects pass `/api/...` on to Render, so the browser sees one address. This matters because the sign-in cookie is
`SameSite=Strict`: it only works when the screens and the API share an address.

**The new files must be on GitHub (`master`) before Render and Vercel can use them.** Commit and push them first.

## 1. Make the secrets

On your computer, in PowerShell:

```powershell
cd tools; uv run hms.py keygen
```

Copy the two printed lines (`JWT_PRIVATE_KEY`, `PII_ENCRYPTION_KEY`) into a private note. Do not paste them anywhere public.
Keep `PII_ENCRYPTION_KEY`: without it the data in the database cannot be read.

## 2. Render: the API and database

1. Sign in to Render with GitHub. **New, then Blueprint**, choose this repository and the `master` branch. Render reads `render.yaml`
   and proposes one web service and one database.
2. It asks for the values marked "set by hand": paste the two keys. For `DB_HOST` put any placeholder for now.
3. After the database exists, open it in Render, find **Connections**, and copy the **internal** host name (it looks like
   `dpg-xxxxxxxx-a`). Open the web service, **Environment**, set `DB_HOST` to it, and redeploy.
4. Watch the deploy log. Success looks like "Started BackendApplication" and the health check turning green. The first start
   builds the database tables. If it stops on `create extension`, open the database's psql command in Render, run
   `create extension if not exists pg_trgm; create extension if not exists btree_gist;`, and redeploy.
5. If the service restarts or reports out of memory, change its plan in `render.yaml` (and in the dashboard) from `0.5c-512mb` to
   `1c-2g`.
6. Note the service's address. If it is not `https://medicore-hms-api.onrender.com`, change that address in **both** `vercel.json`
   files and push.

The free database expires 30 days after creation and has no backups. That is fine for a demo.

## 3. Vercel: the screens and the website

1. Sign in to Vercel with GitHub. **Add New, Project**, import this repository.
2. Project 1: **Root Directory** `apps/web`. Leave the rest; `vercel.json` sets the build. Deploy. The staff app is at the
   project's address and the patient portal at `/portal/`.
3. Project 2: import the same repository again, **Root Directory** `apps/site`, framework preset **Other**. Deploy.

## 4. Load the demo data

The demo logins are created by a script you run from your computer against the hosted database.

1. In Render, open the database, **Access Control** (allow list), and add your computer's address. Remove it again afterwards.
2. Copy `.env` to `.env.hosted` (it is ignored by git) and change `DB_HOST` to the database's **external** host, and `DB_PORT`,
   `DB_NAME`, `DB_USERNAME`, `DB_PASSWORD` to the values shown by Render, and add `DB_SSLMODE=require`.
3. Then, in PowerShell:

```powershell
$env:HMS_ENV_FILE = "..\.env.hosted"; $env:HMS_CREDENTIALS_FILE = "..\tools\.demo-credentials-hosted.txt"; cd tools; uv run hms.py seed-demo
```

The logins (one per role) are written to `tools/.demo-credentials-hosted.txt`. **Never run `seed-demo` on a real database.**

## 5. Check it works

- Staff address: sign in as `demo.super_admin`, reload the page (you should stay signed in), open Patients.
- `/portal/`: the sign-in page loads. In the staff app, open a patient and **Give portal access**, then use the code in the portal.
- Website address: send an appointment request; it appears under **Website requests** in the staff app.
- `https://<api address>/actuator/health` shows UP, while `/actuator/prometheus` and `/swagger-ui.html` are not found.

## 6. Sharing it for debugging or security testing

- **Only with people you have authorised, in writing, for this address.** List what is in scope: the two Vercel addresses and the
  Render API address. Check Vercel's and Render's own rules about security testing before you invite anyone, and tell testers
  what they must not do (for example heavy load or attacking the hosting providers themselves).
- **Share the logins separately from the link.** Do not share `.env`, `.env.hosted` or the keys.
- Vercel can put a gate in front of a project (**Settings, Deployment Protection**). Which kinds are available depends on your
  plan; check before relying on it. The Render API address can still be reached directly.
- Watch Render's logs while testing. Rotate the demo passwords afterwards (run `seed-demo` again) or delete everything.

## Known limits of this setup

- **Anyone calling the Render address directly can pick their own client address**, so the per-address limits on sign-in and the
  public form can be got around. Acceptable for a demo. Findings of that kind are expected.
- Live queue updates may not pass through Vercel; the queue screen then updates every minute instead.
- Two-factor sign-in is off so testers can use the demo passwords; set `REQUIRE_2FA=true` to test it.
- Portal sign-in by SMS is off, and the audit anchor file is not used, because a demo has no separate storage.
- Render's web service sleeps or restarts according to its plan; the first request after a pause can be slow.
- The staff app sends no Content-Security-Policy yet (the API does); add one before real use.

## Taking it down

Delete the two Vercel projects, the Render service and the database in their dashboards. Delete `.env.hosted` and the hosted
credentials file.
