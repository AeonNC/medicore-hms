# Stage 10a: shifts, roster, leave, attendance and self-service

**Goal:** HR plans shifts and leave and records attendance, staff use `/my-work`, and one service reports each person's
unpaid days for a month.

**Spec:** [stage-10-rosters-leave-payroll.md](stage-10-rosters-leave-payroll.md). Payroll (10b) gets its own plan.

**Architecture:** everything lives in the `workforce` module, schema `hr`, with plain SQL through `JdbcClient` like
`WardCareController`. The existing `Staff` entity is unchanged; pay-related staff fields go in `hr.work_profile`.

## Global constraints

- Migration `V30__rosters_leave_attendance.sql`; no applied migration is edited. No new libraries.
- Every endpoint has `@PreAuthorize`; facility resources also use `FacilityScope.require`.
- Public record names are unique across the backend (`ArchitectureIT`).
- "Today" and months use `medicore.timezone`.
- Nothing is committed unless the user asks.

## Review focus

1. A user whose password must be changed (no permissions yet) calls self-service: refused.
2. A staff member sends another person's request id to self-service cancel: not found.
3. Half-day leave on a day also marked: never more than one unpaid day.
4. Two overlapping leave requests at the same moment: one is refused.
5. An overnight shift followed by an early shift the next day: refused when they overlap.

## Task 1: tables and permissions

`V30`: `hr.work_profile` (staff_id pk, weekly_off int[] default `{7}` ISO days, joined_on, left_on), `hr.shift`,
`hr.roster_entry` (starts_at/ends_at local timestamps, published, gist exclusion per staff), `hr.holiday`,
`hr.leave_type`, `hr.leave_request`, `hr.attendance_mark` (pk staff, day), `hr.attendance_method` (pk facility,
effective_from), `hr.locked_month` (pk facility, month). Permissions `roster.manage`, `leave.approve`,
`attendance.manage` to `SUPER_ADMIN`, `HR_MANAGER`, `HOSPITAL_ADMIN`.

## Task 2: shifts, roster, holidays, work profile

Files: `workforce/WorkRules.java` (shared lookups), `workforce/RosterController.java`, test `RosterIT`.

`/api/v1/hr`: `GET /profiles?facilityId`, `PUT /profiles/{staffId}`; `GET|POST /shifts`, `PUT /shifts/{id}/active`;
`GET /roster?facilityId&from&to`, `POST /roster`, `DELETE /roster/{id}`, `POST /roster/publish`;
`GET|POST /holidays`, `DELETE /holidays/{id}`.

Codes: `SHIFT_CLASH`, `NOT_EMPLOYED`, `WRONG_FACILITY`, `OWN_RECORD`, `MONTH_LOCKED`.

`WorkRules` produces: `StaffRow staff(UUID)`, `Profile profile(UUID staffId)`, `Set<LocalDate> holidays(facility, from, to)`,
`boolean workingDay(Profile, Set<LocalDate>, LocalDate)`, `void requireOpen(facility, from, to)`, `UUID ownStaffId()`,
`void lockStaff(UUID)`.

Tests: overlap incl. overnight; drafts become published; another facility's HR refused; own profile refused.

## Task 3: leave

Files: `workforce/LeaveService.java`, `workforce/LeaveController.java`, test `LeaveIT`.

`GET|POST /leave-types`, `PUT /leave-types/{id}` (hospital-wide grant); `GET /leave?facilityId`, `POST /leave`,
`POST /leave/{id}/decision`, `POST /leave/{id}/cancel`; `GET /leave/balances?staffId`.

Codes: `LEAVE_YEAR` (a request cannot cross 1 April), `NO_WORKING_DAYS`, `HALF_DAY_ONE_DATE`, `LEAVE_OVERLAP`, `ALLOWANCE_EXCEEDED`, `NOT_PENDING`, `OWN_LEAVE`.

`LeaveService` produces: `request(staffId, typeId, from, to, halfDay, reason)`, `cancel(requestId, ownerStaffId or null)`,
`decide(requestId, approve, note)`, `list(...)`, `balances(staffId, leaveYear)`.

Days = working days in the range, or 0.5. Allowance is checked per April-March year over pending plus approved.

Tests: weekly off and holiday not counted; overlap; allowance; own approval refused; concurrent requests.

## Task 4: attendance and unpaid days

Files: `workforce/AttendanceService.java` (public), `workforce/AttendanceController.java`, test `AttendanceIT`.

`GET /attendance?facilityId&date`, `PUT /attendance`, `GET /attendance/month?facilityId&month`,
`GET|PUT /attendance/method`.

`AttendanceService` produces (10b uses it):
`MonthAttendance month(UUID facilityId, YearMonth month)`, `void lock(UUID facilityId, YearMonth month)`,
`record MonthAttendance(String method, List<StaffMonth> staff)`,
`record StaffMonth(UUID staffId, String employeeCode, String fullName, int employedDays, BigDecimal unpaidDays,
List<LocalDate> unmarked, int pendingLeave)`.

Unpaid on one day, with `leave` = 0, 0.5 or 1 and `paid` from the leave type:
unpaid leave counts `leave`; a full day of leave ignores marks; with half-day leave only `ABSENT` adds 0.5.
A: marks count only on published rostered days. B: working days up to yesterday; no mark counts as absent.
C: unpaid leave only (HR types the final number on the pay run).

A method change is stored from the first of next month. A locked month reports the same method it was locked under.

Tests: each method, half day, joiner mid-month, month boundary, locked month refuses changes.

## Task 5: self-service API

Files: `workforce/MyWorkController.java`, test `MyWorkIT`.

`GET /api/v1/my-work`, `POST /my-work/leave`, `POST /my-work/leave/{id}/cancel`, `POST /my-work/present`.
`isAuthenticated()` plus a refusal while sign-in set-up is pending. The staff member comes from the session only.

Codes: `NO_STAFF_RECORD`, `SELF_MARK_NOT_USED` (method is not B), `ALREADY_MARKED`.

Tests: review focus 1 and 2; drafts hidden; self-mark only under B.

## Task 6: screens

`apps/web/src/pages/`: `MyWork.tsx` (`/my-work`, every signed-in user), `Roster.tsx` (`/roster`, `roster.manage`; shifts,
week grid, holidays, work profile), `LeaveDesk.tsx` (`/leave`, `leave.approve`), `AttendanceBoard.tsx` (`/attendance`,
`attendance.manage`). Regenerate `api/schema.d.ts`. Browser test `e2e/test_rosters.py`: HR builds and publishes a shift,
the doctor sees it and requests leave, HR approves.

## Task 7: documents and full run

Update `API.md`, `DATA_MODEL.md`, `SECURITY.md`, `app-flow.md`, `implementation.md`. Run all API and browser tests.
