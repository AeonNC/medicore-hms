# Stage 10b: salaries, pay runs and payslips

**Goal:** a monthly pay run per facility that ends in locked, numbered payslips, and each person sees their own.

**Spec:** [stage-10-rosters-leave-payroll.md](stage-10-rosters-leave-payroll.md).

**Architecture:** new `payroll` module, schema `pay`, plain SQL. It reads attendance through
`workforce.AttendanceService` (`month`, `lock`, and a new `hold` that makes finalising wait for leave and attendance
changes in progress) and staff through `StaffDirectory`.

## Global constraints

- Migration `V31__payroll.sql`; no applied migration is edited. No new libraries.
- No PF, ESI, professional tax or TDS. Salary figures never appear in logs or audit details.
- Money is `numeric(12,2)`, rounded half up per line.

## Calculation

`paid = employed days - unpaid days`; `D = calendar days in the month`.
Basic and fixed earnings are `value * paid / D`. Percentage lines are `value% of the reduced basic`. Fixed deductions are
not reduced. Adjustments are added as typed. Under method TOTALS the unpaid days typed on the payslip replace the
pre-filled figure.

## Added while building

- Someone already paid for a month by another facility is left out, with a warning.
- Staff with no joining date count as employed in any month.

## Review focus

1. Attendance changes after the draft was calculated: finalising refuses (`STALE_DRAFT`) instead of paying old figures.
2. Leave approved at the same moment as finalising: one waits for the other.
3. Someone with payroll rights edits their own salary, adjustment or unpaid days, or deletes a draft to drop one: refused.
4. A fixed deduction larger than the pay: finalising refuses (`NEGATIVE_NET`).
5. A direct database update to a finalised payslip: refused by trigger.

## Task 1: failing tests

`PayrollIT` (extends `WorkforceTest`) covering the calculation, finalise and lock, stale draft, adjustments, TOTALS,
negative net, permissions, own records and self-service.

## Task 2: database and API

`V31`: `pay.component` (name, kind, calc), `pay.salary_structure` (staff, from month, basic), `pay.salary_line`,
`pay.run` (facility + month unique, DRAFT/FINALISED), `pay.payslip`, `pay.payslip_line`, and triggers that refuse any
insert, update or delete on a finalised run. Permissions `payroll.manage` (super admin, HR manager, new
`PAYROLL_OFFICER`) and `payroll.finalise` (super admin, HR manager); both added to `AccessService.PRIVILEGED`.

Files: `payroll/PayCalculator.java` (the arithmetic), `payroll/SalaryController.java`, `payroll/PayRunController.java`,
`payroll/MyPayslipController.java`.

`/api/v1/payroll`: `GET|POST /components`, `PUT /components/{id}/active`; `GET /salaries?facilityId`,
`GET|POST /salaries/{staffId}`; `GET|POST /runs`, `GET|DELETE /runs/{id}`, `POST /runs/{id}/recalculate`,
`POST /runs/{id}/finalise`, `POST /payslips/{id}/adjustments`, `DELETE /adjustments/{id}`,
`PUT /payslips/{id}/unpaid-days`. `GET /api/v1/my-work/payslips`.

Codes: `OWN_SALARY`, `OWN_PAYSLIP`, `MONTH_LOCKED`, `FUTURE_MONTH`, `RUN_EXISTS`, `RUN_FINALISED`, `NOT_TOTALS`,
`MONTH_NOT_OVER`, `STALE_DRAFT`, `NEGATIVE_NET`, `NOTHING_TO_PAY`.

## Task 3: screens

`Payroll.tsx` (`/payroll`: pay runs, salaries, components), `PayRun.tsx` (`/payroll/:id`), payslips on `MyWork.tsx`,
printing through the existing `printSlip`. Browser test `e2e/test_payroll.py`.

## Task 4: documents and full run
