# Stage 10: rosters, leave, attendance and payroll (design)

Status: **approved 2026-12-01**. "Decided by you" marks your choices; everything else is a proposal you can change.

## Intent

HR plans shifts, records leave and attendance, and runs a monthly pay run that ends in locked payslips. Staff with a
login see their own roster, leave and payslips. Done when a locked pay run with payslips works in the browser.

## Decided by you

- Staff get self-service, and HR can still enter everything for staff without a login.
- All three ways of recording attendance are built.

## Approaches

Attendance feeding payroll: (A) roster plus exceptions, (B) daily marking, (C) monthly totals typed by HR. **You chose all
three.**

How the three live together:

| Option | Trade-off | |
|---|---|---|
| One setting per facility | One rule for everyone in a pay run; easy to explain and test | **Proposed** |
| Chosen on each pay run | Flexible, but daily marking has to be known before the month starts | |
| Set per staff member | Most flexible; one run mixes three rules and mistakes are hard to spot | |

The default is A. Changing it takes effect from the next month. A pay run records the method it used.

## Two parts, built in order

- **10a:** shifts, roster, holidays, leave, attendance and the self-service screen (`workforce` module).
- **10b:** salary structures, pay runs and payslips (new `payroll` module, which reads `workforce` through a public service).

## Work profile

Added to each staff member: weekly off day or days (default Sunday), joining date and leaving date (both optional).

## Shifts and roster

- Each facility defines its shifts: name, start, end. A shift may cross midnight.
- HR assigns shifts by week and department. Two shifts of one person may not overlap.
- An assignment is a draft until published. Staff see published ones only. Changing a published day needs publishing again.

## Holidays and leave

- Holiday list per facility.
- Leave types are set by HR: name, paid or unpaid, optional yearly allowance in days. None are built in as law.
- The leave year is April to March. A balance is the allowance less approved days. No carry-forward.
- A request covers a date range, or half of one day. Weekly off days and holidays inside it are not counted.
- States: pending, approved, rejected, cancelled. Overlapping requests and going over an allowance are refused.
- A request cannot cross 1 April. Staff request and cancel their own pending requests. HR approves, rejects, enters leave for others and cancels approved
  leave. Nobody approves their own.
- Leave touching a month with a finalised pay run cannot be approved or cancelled.

## Attendance

A **working day** is a day that is not a weekly off or holiday, between joining and leaving. Marks are present, absent or
half day. Approved leave overrides a mark.

| Method | Unpaid days counted in a month |
|---|---|
| A. Roster plus exceptions (default) | Published rostered days marked absent (1) or half (0.5), plus unpaid leave. A day not rostered is never deducted for absence |
| B. Daily marking | Working days marked absent (1), half (0.5) or **not marked** (1), plus unpaid leave |
| C. Monthly totals | The number HR types on the draft run, pre-filled with approved unpaid leave |

- In B, staff may mark themselves present for today only. HR may mark or correct any past day. The draft run lists
  unmarked days so they can be fixed before finalising.
- Self-marking from a browser does not prove someone was at work. This is written into `docs/SECURITY.md`.
- Marks in a finalised month cannot change.

## Salary and pay run

- **Components** are set up by the hospital: name, earning or deduction, and either a fixed amount or a percentage of basic.
  Basic is the one built-in earning. **No PF, ESI, professional tax or TDS calculation.**
- **Salary structure:** per staff member, with the month it starts from. A change adds a new one; old ones stay.
- **Pay run:** one per facility per month, `DRAFT` then `FINALISED`. A draft can be recalculated or deleted.
- **Calculation:** amounts are for a full month. Paid days = days employed in the month less unpaid days.
  Each earning is multiplied by paid days ÷ calendar days in the month. Percentage components use the reduced basic;
  fixed deductions are not reduced. Two decimals, half up, per line. *(An accountant should confirm this.)*
- **Adjustments:** one-off earning or deduction on a draft payslip, with a reason. Recalculating keeps them.
- **Warnings:** staff with no salary structure are listed and left out; pending leave and unmarked days are listed.
- **Finalise:** refused before the month has ended or if any net pay is below zero. Payslips get numbers
  (`PAY/2026-27/000001`), names and amounts are copied onto them, and the database refuses later changes. Mistakes are
  corrected by an adjustment in a later month.
- **Payslip:** screen page printed with the browser's "Save as PDF", as lab reports are. No new libraries.

## Who can do what

| Permission | Super admin | HR manager | Payroll officer (new role) | Hospital admin |
|---|---|---|---|---|
| Manage shifts, roster, holidays, attendance | yes | yes | no | yes |
| Approve leave | yes | yes | no | yes |
| Salary structures and draft runs | yes | yes | yes | no |
| Finalise a pay run | yes | yes | no | no |

- Every permission is limited to the facilities of the grant.
- Payroll permissions are privileged: only someone holding them can grant them.
- Nobody can change their own salary structure, add an adjustment to their own payslip, approve their own leave or mark
  their own past attendance.
- Self-service needs no new permission, only a login linked to a staff record. It takes the staff member from the session,
  never from the request, and shows finalised payslips only.
- Salary figures never appear in logs or audit details.

## Screens

`/my-work` (my roster, leave, attendance, payslips), `/roster`, `/leave`, `/attendance`, `/payroll`. Usable on a phone.

## Tests that must pass

- A finalised run cannot change, through the API or the database.
- Totals equal the sum of payslips.
- Only payroll roles and the owner see a salary or payslip; one person cannot read another's.
- Each attendance method gives the expected unpaid days, including a half day, a mid-month joiner and a month boundary.
- Overlapping shifts and overlapping leave are refused, including two requests at once.

## Not in this stage

Statutory deductions and tax, bank transfer files, bank or PAN details, overtime and night allowances, shift swaps,
leave carry-forward and accrual, notifications, biometric devices.

## Left to the builder

Table layout (migrations from V30), endpoint shapes, screen layout.
