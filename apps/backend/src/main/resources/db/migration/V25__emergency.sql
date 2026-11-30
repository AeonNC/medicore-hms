-- Set when an unidentified patient turns out to have an existing record. The records are linked, not merged.
alter table patient.patient add column same_as uuid references patient.patient;

create schema if not exists emergency;

create table emergency.visit (
  id            uuid primary key,
  visit_number  text not null unique,
  patient_id    uuid not null references patient.patient,
  encounter_id  uuid not null unique references clinical.encounter,
  facility_id   uuid not null references org.facility,
  doctor_id     uuid not null references hr.staff,
  arrived_at    timestamptz not null default now(),
  arrival_mode  text not null check (arrival_mode in ('WALK_IN', 'AMBULANCE', 'POLICE', 'REFERRAL', 'OTHER')),
  complaint     text not null,
  unidentified  boolean not null,
  description   text,
  category      text check (category in ('IMMEDIATE', 'VERY_URGENT', 'URGENT', 'STANDARD', 'NON_URGENT')),
  status        text not null check (status in ('WAITING', 'IN_TREATMENT', 'CLOSED')),
  bay           text,
  outcome       text check (outcome in ('DISCHARGED', 'ADMITTED', 'TRANSFERRED', 'LEFT_BEFORE_COMPLETION', 'DECEASED')),
  outcome_note  text,
  closed_at     timestamptz,
  matched_to    uuid references patient.patient,
  created_at    timestamptz not null default now(),
  created_by    uuid,
  updated_at    timestamptz not null default now(),
  updated_by    uuid,
  version       bigint not null default 0,
  deleted_at    timestamptz,
  -- A closed visit has exactly one outcome; an open one has none.
  check ((status = 'CLOSED') = (outcome is not null))
);
create unique index emergency_open_patient_uq on emergency.visit (patient_id) where status <> 'CLOSED' and deleted_at is null;
create index on emergency.visit (facility_id, status);

insert into access.permission (code, description) values
  ('emergency.read',     'View the emergency tracking board'),
  ('emergency.register', 'Register emergency arrivals'),
  ('emergency.triage',   'Triage and start treatment'),
  ('emergency.close',    'Record the outcome of an emergency visit');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'emergency.read'), ('SUPER_ADMIN', 'emergency.register'), ('SUPER_ADMIN', 'emergency.triage'),
  ('SUPER_ADMIN', 'emergency.close'),
  ('DOCTOR', 'emergency.read'), ('DOCTOR', 'emergency.register'), ('DOCTOR', 'emergency.triage'), ('DOCTOR', 'emergency.close'),
  ('NURSE', 'emergency.read'), ('NURSE', 'emergency.register'), ('NURSE', 'emergency.triage'),
  ('RECEPTIONIST', 'emergency.read'), ('RECEPTIONIST', 'emergency.register')
) as g(role_code, permission_code) on g.role_code = r.code;
