create schema if not exists bloodbank;

create table bloodbank.donor (
  id            uuid primary key,
  donor_number  text not null unique,
  facility_id   uuid not null references org.facility,
  name          text not null,
  sex           text not null check (sex in ('MALE', 'FEMALE', 'OTHER')),
  date_of_birth date not null,
  phone_enc     text,
  abo           text check (abo in ('A', 'B', 'AB', 'O')),
  rh            text check (rh in ('POSITIVE', 'NEGATIVE')),
  deferred      boolean not null default false,      -- permanently, after a reactive screening
  created_at    timestamptz not null default now()
);

create table bloodbank.donation (
  id               uuid primary key,
  donation_number  text not null unique,
  donor_id         uuid not null references bloodbank.donor,
  collected_at     timestamptz not null default now(),
  volume_ml        int not null check (volume_ml between 100 and 600),
  status           text not null check (status in ('AWAITING_SCREENING', 'CLEARED', 'REJECTED')),
  hiv_reactive     boolean,
  hbsag_reactive   boolean,
  hcv_reactive     boolean,
  syphilis_reactive boolean,
  malaria_reactive boolean,
  screened_by_name text,
  screened_at      timestamptz,
  collected_by_name text not null
);
create index on bloodbank.donation (donor_id, collected_at);

create table bloodbank.unit (
  id               uuid primary key,
  unit_number      text not null unique,
  donation_id      uuid not null references bloodbank.donation,
  facility_id      uuid not null references org.facility,
  component        text not null check (component in ('WHOLE_BLOOD', 'PRBC', 'FFP', 'PLATELETS', 'CRYO')),
  abo              text check (abo in ('A', 'B', 'AB', 'O')),
  rh               text check (rh in ('POSITIVE', 'NEGATIVE')),
  expires_at       timestamptz not null,
  status           text not null check (status in ('QUARANTINE', 'AVAILABLE', 'RESERVED', 'ISSUED', 'TRANSFUSED', 'DISCARDED')),
  reserved_for     uuid,
  discard_reason   text,
  -- A unit outside quarantine or the bin always has a confirmed group.
  check (status in ('QUARANTINE', 'DISCARDED') or (abo is not null and rh is not null))
);
create index on bloodbank.unit (facility_id, status, expires_at);

create table bloodbank.request (
  id                uuid primary key,
  request_number    text not null unique,
  patient_id        uuid not null references patient.patient,
  encounter_id      uuid not null references clinical.encounter,
  facility_id       uuid not null references org.facility,
  component         text not null,
  quantity          int not null check (quantity between 1 and 20),
  urgency           text not null check (urgency in ('ROUTINE', 'URGENT')),
  reason            text not null,
  status            text not null check (status in ('OPEN', 'FULFILLED', 'CANCELLED')),
  requested_by_name text not null,
  requested_at      timestamptz not null default now()
);
create index on bloodbank.request (facility_id, status);
create index on bloodbank.request (patient_id);

-- Append-only. The patient's group is what was found on the sample tested for this match.
create table bloodbank.crossmatch (
  id             uuid primary key,
  request_id     uuid not null references bloodbank.request,
  unit_id        uuid not null references bloodbank.unit,
  patient_abo    text not null,
  patient_rh     text not null,
  compatible     boolean not null,
  tested_by_name text not null,
  tested_at      timestamptz not null default now()
);
create index on bloodbank.crossmatch (request_id, unit_id, tested_at);

create table bloodbank.issue (
  id              uuid primary key,
  request_id      uuid not null references bloodbank.request,
  unit_id         uuid not null references bloodbank.unit,
  issued_by_name  text not null,
  collected_by    text not null,
  issued_at       timestamptz not null default now(),
  returned_at     timestamptz,
  return_reason   text,
  transfused_at   timestamptz,
  transfusion_note text
);
-- A unit is out at most once at a time, whatever races the application loses.
create unique index issue_unit_out_uq on bloodbank.issue (unit_id) where returned_at is null;

insert into access.role (code, name) values ('BLOOD_BANK_TECH', 'Blood bank technician');

insert into access.permission (code, description) values
  ('bb.read',      'View blood stock and requests'),
  ('bb.donor',     'Register donors and donations'),
  ('bb.screen',    'Enter donation screening results'),
  ('bb.request',   'Request blood for a patient'),
  ('bb.issue',     'Cross-match, issue, take back and discard blood'),
  ('bb.transfuse', 'Record a transfusion');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'bb.read'), ('SUPER_ADMIN', 'bb.donor'), ('SUPER_ADMIN', 'bb.screen'), ('SUPER_ADMIN', 'bb.request'),
  ('SUPER_ADMIN', 'bb.issue'), ('SUPER_ADMIN', 'bb.transfuse'),
  ('BLOOD_BANK_TECH', 'org.read'), ('BLOOD_BANK_TECH', 'bb.read'), ('BLOOD_BANK_TECH', 'bb.donor'),
  ('BLOOD_BANK_TECH', 'bb.screen'), ('BLOOD_BANK_TECH', 'bb.issue'),
  ('PATHOLOGIST', 'bb.read'), ('PATHOLOGIST', 'bb.screen'),
  ('DOCTOR', 'bb.read'), ('DOCTOR', 'bb.request'), ('DOCTOR', 'bb.transfuse'),
  ('NURSE', 'bb.read'), ('NURSE', 'bb.transfuse')
) as g(role_code, permission_code) on g.role_code = r.code
on conflict do nothing;
