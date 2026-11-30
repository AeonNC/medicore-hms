create extension if not exists btree_gist with schema public;

create schema if not exists theatre;

create table theatre.theatre (
  id          uuid primary key,
  facility_id uuid not null references org.facility,
  code        text not null,
  name        text not null,
  active      boolean not null default true,
  created_at  timestamptz not null default now(),
  created_by  uuid,
  updated_at  timestamptz not null default now(),
  updated_by  uuid,
  version     bigint not null default 0,
  deleted_at  timestamptz
);
create unique index theatre_code_uq on theatre.theatre (facility_id, code) where deleted_at is null;

create table theatre.surgery (
  id              uuid primary key,
  surgery_number  text not null unique,
  patient_id      uuid not null references patient.patient,
  encounter_id    uuid not null references clinical.encounter,
  facility_id     uuid not null references org.facility,
  theatre_id      uuid not null references theatre.theatre,
  surgeon_id      uuid not null references hr.staff,
  anaesthetist    text not null,
  procedure_name  text not null,
  urgency         text not null check (urgency in ('ELECTIVE', 'EMERGENCY')),
  starts_at       timestamptz not null,
  ends_at         timestamptz not null,
  tariff_id       uuid references billing.tariff,
  status          text not null check (status in ('BOOKED', 'IN_PROGRESS', 'RECOVERY', 'COMPLETED', 'CANCELLED')),
  cancel_reason   text,
  bill_id         uuid,
  created_at      timestamptz not null default now(),
  created_by      uuid,
  updated_at      timestamptz not null default now(),
  updated_by      uuid,
  version         bigint not null default 0,
  deleted_at      timestamptz,
  check (ends_at > starts_at),
  -- Nobody and no room is in two operations at once, whatever races the application loses. Back to back is allowed.
  constraint surgery_theatre_free exclude using gist (theatre_id with =, tstzrange(starts_at, ends_at) with &&)
    where (status <> 'CANCELLED' and deleted_at is null),
  constraint surgery_surgeon_free exclude using gist (surgeon_id with =, tstzrange(starts_at, ends_at) with &&)
    where (status <> 'CANCELLED' and deleted_at is null)
);
create index on theatre.surgery (facility_id, starts_at);
create index on theatre.surgery (encounter_id);

create table theatre.checklist (
  surgery_id uuid not null references theatre.surgery,
  stage      text not null check (stage in ('PREOP', 'SIGN_IN', 'TIME_OUT', 'SIGN_OUT')),
  items      text not null,               -- the confirmed statements, one per line, as they read at the time
  by_name    text not null,
  done_at    timestamptz not null default now(),
  primary key (surgery_id, stage)
);

-- Append-only: a correction is another note.
create table theatre.note (
  id         uuid primary key,
  surgery_id uuid not null references theatre.surgery,
  kind       text not null check (kind in ('OPERATION', 'ANAESTHESIA')),
  text       text not null,
  by_name    text not null,
  written_at timestamptz not null default now()
);
create index on theatre.note (surgery_id, written_at);

insert into access.role (code, name) values ('OT_COORDINATOR', 'Operation theatre coordinator');

insert into access.permission (code, description) values
  ('ot.read',      'View the theatre schedule and surgery records'),
  ('ot.manage',    'Maintain operation theatres'),
  ('ot.book',      'Book, move and cancel surgery'),
  ('ot.checklist', 'Complete surgical checklists'),
  ('ot.note',      'Start and finish operations and write their notes');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'ot.read'), ('SUPER_ADMIN', 'ot.manage'), ('SUPER_ADMIN', 'ot.book'), ('SUPER_ADMIN', 'ot.checklist'),
  ('SUPER_ADMIN', 'ot.note'),
  ('OT_COORDINATOR', 'org.read'), ('OT_COORDINATOR', 'staff.read'), ('OT_COORDINATOR', 'ot.read'),
  ('OT_COORDINATOR', 'ot.manage'), ('OT_COORDINATOR', 'ot.book'),
  ('HOSPITAL_ADMIN', 'ot.manage'), ('HOSPITAL_ADMIN', 'ot.read'),
  ('DOCTOR', 'ot.read'), ('DOCTOR', 'ot.book'), ('DOCTOR', 'ot.checklist'), ('DOCTOR', 'ot.note'),
  ('NURSE', 'ot.read'), ('NURSE', 'ot.checklist')
) as g(role_code, permission_code) on g.role_code = r.code
on conflict do nothing;
