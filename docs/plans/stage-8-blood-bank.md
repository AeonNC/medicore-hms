# Stage 8: blood bank

Requirement BB in [../technical-requirements.md](../technical-requirements.md).

**The medical rules below are working assumptions. A blood bank medical officer must confirm them against current Indian
regulations before real use.**

## Safety rules (server-enforced)
- A donation's units are quarantined until screening (HIV, hepatitis B, hepatitis C, syphilis, malaria) is entered. Any
  reactive result discards every unit of that donation and defers the donor permanently.
- A unit is issued only if it is screened clear, not expired, ABO/Rh compatible, and has a compatible cross-match for that
  request made in the last 72 hours.
- Compatibility: red cells follow red-cell rules and Rh-negative patients get Rh-negative; whole blood and platelets must be
  the same ABO group; plasma and cryoprecipitate follow plasma rules.
- The patient's group is recorded at cross-match. A different group from an earlier record for that patient is refused.
- A unit cannot be issued twice (row lock plus a unique index).
- A returned unit goes back to stock only if returned within 30 minutes with the seal intact; otherwise it is discarded.

## Assumptions
| Item | Value |
|---|---|
| Donor age | 18 to 65 |
| Gap between donations | 90 days (male), 120 days (female and others) |
| Shelf life | whole blood 35 days, red cells 42, platelets 5, plasma 365, cryoprecipitate 365 |

## Not covered
Emergency release of uncross-matched O negative blood, component separation workflow, antibody screening, adverse
transfusion reaction forms, donor counselling, charges, blood group labels and barcodes.

## Permissions (new role `BLOOD_BANK_TECH`)
| Permission | Roles (plus super administrator) |
|---|---|
| `bb.read` (stock and requests) | blood bank technician, pathologist, doctor, nurse |
| `bb.donor` (donors and donations) | blood bank technician |
| `bb.screen` | blood bank technician, pathologist |
| `bb.request` | doctor |
| `bb.issue` (cross-match, issue, return, discard) | blood bank technician |
| `bb.transfuse` | doctor, nurse |
