-- Pay-related facts about a staff member. A missing row means: Sunday off, employed all along.
create table hr.work_profile (
  staff_id    uuid primary key references hr.staff,
  weekly_off  int[] not null default '{7}',   -- ISO days, 1 = Monday
  joined_on   date,
  left_on     date,
  check (left_on is null or joined_on is null or left_on >= joined_on)
);

create table hr.shift (
  id           uuid primary key,
  facility_id  uuid not null references org.facility,
  name         text not null,
  start_time   time not null,
  end_time     time not null,                 -- earlier than the start means the next day
  active       boolean not null default true,
  check (start_time <> end_time)
);
create unique index shift_name_uq on hr.shift (facility_id, lower(name));

-- Times are the hospital's wall clock, copied from the shift so that later shift changes do not rewrite history.
create table hr.roster_entry (
  id           uuid primary key,
  staff_id     uuid not null references hr.staff,
  facility_id  uuid not null references org.facility,
  work_date    date not null,
  shift_id     uuid not null references hr.shift,
  starts_at    timestamp not null,
  ends_at      timestamp not null,
  published    boolean not null default false,
  constraint roster_no_overlap exclude using gist (staff_id with =, tsrange(starts_at, ends_at) with &&)
);
create index on hr.roster_entry (facility_id, work_date);

create table hr.holiday (
  id           uuid primary key,
  facility_id  uuid not null references org.facility,
  day          date not null,
  name         text not null,
  unique (facility_id, day)
);

create table hr.leave_type (
  id           uuid primary key,
  name         text not null,
  paid         boolean not null,
  yearly_days  numeric(5,1) check (yearly_days > 0),   -- null: no limit
  active       boolean not null default true
);
create unique index leave_type_name_uq on hr.leave_type (lower(name));

create table hr.leave_request (
  id              uuid primary key,
  staff_id        uuid not null references hr.staff,
  facility_id     uuid not null references org.facility,
  type_id         uuid not null references hr.leave_type,
  from_date       date not null,
  to_date         date not null,
  half_day        boolean not null default false,
  days            numeric(5,1) not null check (days > 0),
  reason          text,
  status          text not null check (status in ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')),
  requested_at    timestamptz not null default now(),
  requested_by    uuid,
  decided_by_name text,
  decided_at      timestamptz,
  decision_note   text,
  check (to_date >= from_date),
  check (not half_day or from_date = to_date)
);
create index on hr.leave_request (staff_id, from_date);
create index on hr.leave_request (facility_id, status);

create table hr.attendance_mark (
  staff_id        uuid not null references hr.staff,
  day             date not null,
  status          text not null check (status in ('PRESENT', 'ABSENT', 'HALF_DAY')),
  self_marked     boolean not null default false,
  marked_by_name  text not null,
  marked_at       timestamptz not null default now(),
  primary key (staff_id, day)
);

create table hr.attendance_method (
  facility_id     uuid not null references org.facility,
  effective_from  date not null,               -- first day of a month
  method          text not null check (method in ('ROSTER', 'DAILY', 'TOTALS')),
  primary key (facility_id, effective_from)
);

-- A finalised pay run closes the month: leave, attendance and roster in it no longer change.
create table hr.locked_month (
  facility_id  uuid not null references org.facility,
  month        date not null,
  method       text not null,
  locked_at    timestamptz not null default now(),
  primary key (facility_id, month)
);

insert into access.permission (code, description) values
  ('roster.manage',     'Plan shifts, rosters and holidays'),
  ('leave.approve',     'Enter, approve and cancel staff leave'),
  ('attendance.manage', 'Record staff attendance');

insert into access.role_permission (role_id, permission_code)
select r.id, p.code
from access.role r
cross join (values ('roster.manage'), ('leave.approve'), ('attendance.manage')) as p(code)
where r.code in ('SUPER_ADMIN', 'HR_MANAGER', 'HOSPITAL_ADMIN');
