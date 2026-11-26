create schema if not exists sched;

-- Weekly OPD timetable per doctor; slots are computed from it on demand.
create table sched.availability (
  id            uuid primary key,
  doctor_id     uuid not null references hr.staff,
  facility_id   uuid not null references org.facility,
  day_of_week   int not null check (day_of_week between 1 and 7),   -- ISO: 1 = Monday
  start_time    time not null,
  end_time      time not null,
  slot_minutes  int not null check (slot_minutes between 5 and 120),
  created_at    timestamptz not null default now(),
  created_by    uuid,
  updated_at    timestamptz not null default now(),
  updated_by    uuid,
  version       bigint not null default 0,
  deleted_at    timestamptz,
  check (end_time > start_time)
);
create index on sched.availability (doctor_id, day_of_week) where deleted_at is null;

create table sched.appointment (
  id            uuid primary key,
  patient_id    uuid not null references patient.patient,
  doctor_id     uuid not null references hr.staff,
  facility_id   uuid not null references org.facility,
  start_at      timestamptz not null,
  end_at        timestamptz not null,
  source        text not null check (source in ('BOOKED', 'WALK_IN')),
  type          text not null check (type in ('NEW', 'FOLLOW_UP', 'TELECONSULT')),
  status        text not null check (status in ('BOOKED', 'CHECKED_IN', 'IN_CONSULTATION', 'COMPLETED', 'CANCELLED', 'NO_SHOW')),
  reason        text,
  cancel_reason text,
  created_at    timestamptz not null default now(),
  created_by    uuid,
  updated_at    timestamptz not null default now(),
  updated_by    uuid,
  version       bigint not null default 0,
  deleted_at    timestamptz
);
-- The invariant "one booked patient per doctor slot" is enforced here, so concurrent bookings cannot both succeed.
create unique index appointment_slot_uq on sched.appointment (doctor_id, start_at)
  where source = 'BOOKED' and status not in ('CANCELLED', 'NO_SHOW') and deleted_at is null;
create index on sched.appointment (facility_id, start_at);
create index on sched.appointment (patient_id, start_at);

create table sched.token_counter (
  doctor_id   uuid not null references hr.staff,
  token_date  date not null,
  last_number int not null,
  primary key (doctor_id, token_date)
);

create table sched.queue_token (
  id              uuid primary key,
  appointment_id  uuid not null unique references sched.appointment,
  doctor_id       uuid not null references hr.staff,
  token_date      date not null,
  token_number    int not null,
  status          text not null check (status in ('WAITING', 'CALLED', 'SERVED', 'SKIPPED')),
  called_at       timestamptz,
  created_at      timestamptz not null default now(),
  created_by      uuid,
  updated_at      timestamptz not null default now(),
  updated_by      uuid,
  version         bigint not null default 0,
  deleted_at      timestamptz,
  unique (doctor_id, token_date, token_number)
);
