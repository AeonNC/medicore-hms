# Testing guide

How to test MediCore HMS. Commands are for PowerShell and start from the repository root.

## 1. What exists

| Layer | Where | What it covers |
|---|---|---|
| API integration | `apps/backend/src/test/java` | Real application against a throwaway PostgreSQL 18 container: rules, permissions, audit, concurrency |
| Architecture | `ArchitectureIT` | Module boundaries and endpoint rules |
| Web static checks | `apps/web` | Lint and type-checked build |
| Browser (end to end) | `e2e/` | Main journeys: sign-in, reception, OPD, inpatient; text sizes, sideways scrolling and phone menu (`test_layout.py`) |
| CI | `.github/workflows/ci.yml` | All of the above on pull requests and pushes to `master` |

There are no web unit or component tests today.

## 2. One-time setup on this machine

Keep tools and caches on `D:`. In each new terminal:

```powershell
$env:JAVA_HOME = (Get-ChildItem D:\dev-cache\tools -Directory -Filter jdk-21* | Select-Object -First 1).FullName
$env:GRADLE_USER_HOME = "D:\dev-cache\gradle"
$env:npm_config_cache = "D:\dev-cache\npm"
$env:UV_CACHE_DIR = "D:\dev-cache\uv"
$env:PLAYWRIGHT_BROWSERS_PATH = "D:\dev-cache\playwright"
```

API tests need Docker running. They never touch your `medicore_hms` database.

## 3. Run the tests

All API tests:

```powershell
cd apps/backend; .\gradlew.bat test
```

One test class:

```powershell
cd apps/backend; .\gradlew.bat test --tests com.medicore.hms.InpatientIT
```

The HTML report is at `apps/backend/build/reports/tests/test/index.html`.

Web checks:

```powershell
cd apps/web; npm install; npx oxlint src; npm run build
```

Browser tests need the API, the web app and DEMO data. Follow the [README](../README.md) setup; `seed-demo` writes into
your local database, so never point it at real data. Then:

The website tests also need the built site served on port 4174, in its own terminal:

```powershell
node apps/site/build.mjs; node apps/site/serve.mjs
```

```powershell
cd e2e; uv run playwright install chromium; uv run pytest
```

## 4. Rules for new work

1. Write the failing test first, see it fail for the right reason, then write the code.
2. Extend `IntegrationTest`; it provides `user`, `userAt`, `facility`, `patientJson`, `bearer` and `call`.
3. For every new endpoint, test:
   - the success case;
   - a role without the permission (403);
   - a user limited to another facility (403);
   - restricted patient without break-glass (403), if it exposes a patient;
   - invalid input (400) and conflicting state (409);
   - the audit entry, if it reads or changes patient data.
4. Test database rules directly where they protect safety: no double booking, no negative stock, no overpayment.
5. Add a concurrent test wherever two people can take the same thing (slot, bed, theatre, blood unit).
6. Use made-up data only. Never copy real patient data into tests, seeds or screenshots.
7. Add or extend one browser test for each new main journey.

## 5. Must-pass cases for planned work

| Area | Cases |
|---|---|
| Password and 2FA | Wrong current password; old password stops working; other sessions end; temporary password forces change; wrong, expired or reused code; recovery code works once; failures count toward lockout |
| Lab and radiology | Unvalidated result is not reported; critical value raises an alert; correction keeps the original |
| Billing and insurance | Refund never exceeds paid; bed days counted correctly across midnight and transfers; claim totals match the bill |
| Emergency | Unidentified patient can be registered and later matched; every visit ends with one outcome |
| Theatre | Two bookings for the same theatre or surgeon at once: one fails; surgery cannot start with the checklist incomplete |
| Blood bank | Unscreened, expired or incompatible unit cannot be issued; one unit cannot be issued twice |
| Payroll (built) | Finalised run cannot change; totals equal the sum of payslips; only payroll roles see salaries |
| Ambulance, diet, housekeeping (built) | One vehicle cannot hold two active trips; finishing cleaning frees the bed |
| Birth and death (built) | Numbers are consecutive; entries cannot be deleted; a deceased patient cannot be booked |
| Restricted database account, audit anchor, retention (built) | The application works as `medicore_app`; audit rows cannot be changed by it; a rewritten anchored row is caught |
| Offline (removed from scope) | Same operation sent twice applies once; every conflict rule in [OFFLINE_SYNC.md](OFFLINE_SYNC.md) |

## 6. Website and screen checklist

Run before each release, on the public site and, where it applies, the staff app.

- [ ] Widths 360 (phone), 768 (tablet), 1024 and 1440 (desktop): no sideways scrolling, nothing cut off
- [ ] Only the agreed text sizes and colours are used; nothing under 14 px (design rules in [technical-requirements.md](technical-requirements.md))
- [ ] No purple, glow, gradient, blur or glass effects, and no shiny or animated text
- [ ] Wording is plain; text contrast is at least 4.5:1; touch targets are at least 44 px
- [ ] Call to action visible without scrolling; sticky button does not cover content or the cookie banner
- [ ] Unknown address shows the 404 page
- [ ] Every page has its own title and description; link preview shows the Open Graph image
- [ ] Favicon appears in the tab and on a phone home screen
- [ ] `/robots.txt` and `/sitemap.xml` load; sitemap lists only public pages; staff app is `noindex`
- [ ] Every meaningful image has alt text
- [ ] Loading, empty and error states appear (try a slow connection and a stopped API)
- [ ] Empty and invalid form submits show errors beside fields and keep typed values
- [ ] Successful form submit reaches the thank-you page once
- [ ] No analytics or optional cookies before consent; refusing works; no personal data in analytics requests
- [ ] Privacy policy and terms are linked from every public page
- [ ] Whole journey works with the keyboard only
- [ ] Lighthouse on public pages: performance, accessibility, best practices and SEO each 90 or more *(proposed)*

## 7. Before saying something is done

- The relevant tests were run after the last change, and their output was read.
- CI is green on the pull request.
- For screen changes, the screen was opened and used.
- Anything skipped or not verified is stated in the pull request.
