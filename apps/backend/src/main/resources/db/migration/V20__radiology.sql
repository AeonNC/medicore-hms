create schema if not exists radiology;

create table radiology.procedure (
  id          uuid primary key,
  code        text not null,
  name        text not null,
  modality    text not null check (modality in ('XRAY', 'ULTRASOUND', 'CT', 'MRI', 'OTHER')),
  price       numeric(12, 2) not null check (price >= 0),
  gst_rate    numeric(4, 2) not null,
  active      boolean not null default true,
  created_at  timestamptz not null default now(),
  created_by  uuid,
  updated_at  timestamptz not null default now(),
  updated_by  uuid,
  version     bigint not null default 0,
  deleted_at  timestamptz
);
create unique index radiology_procedure_code_uq on radiology.procedure (code) where deleted_at is null;

-- One procedure for one patient. The procedure is copied as it was when ordered.
create table radiology.imaging_order (
  id               uuid primary key,
  order_number     text not null unique,
  accession_number text unique,
  patient_id       uuid not null references patient.patient,
  encounter_id     uuid not null references clinical.encounter,
  facility_id      uuid not null references org.facility,
  procedure_id     uuid not null references radiology.procedure,
  procedure_name   text not null,
  modality         text not null,
  price            numeric(12, 2) not null,
  gst_rate         numeric(4, 2) not null,
  priority         text not null check (priority in ('ROUTINE', 'URGENT')),
  status           text not null check (status in ('ORDERED', 'SCHEDULED', 'PERFORMED', 'REPORTED', 'SIGNED', 'CANCELLED')),
  clinical_notes   text,
  ordered_by_name  text not null,
  scheduled_at     timestamptz,
  performed_at     timestamptz,
  study_uid        text,
  cancel_reason    text,
  bill_id          uuid,
  created_at       timestamptz not null default now(),
  created_by       uuid,
  updated_at       timestamptz not null default now(),
  updated_by       uuid,
  version          bigint not null default 0,
  deleted_at       timestamptz
);
create index on radiology.imaging_order (facility_id, status);
create index on radiology.imaging_order (patient_id);
create index on radiology.imaging_order (encounter_id);

-- A draft is edited until it is signed; after that, changes are addenda (new rows).
create table radiology.report (
  id                   uuid primary key,
  order_id             uuid not null references radiology.imaging_order,
  findings             text not null,
  impression           text not null,
  author_name          text not null,
  signed_by_name       text,
  signed_at            timestamptz,
  supersedes_id        uuid references radiology.report,
  addendum_reason      text,
  critical_raised_at   timestamptz,
  acknowledged_by_name text,
  acknowledged_at      timestamptz,
  acknowledge_note     text,
  created_at           timestamptz not null default now(),
  created_by           uuid,
  updated_at           timestamptz not null default now(),
  updated_by           uuid,
  version              bigint not null default 0,
  deleted_at           timestamptz
);
create index on radiology.report (order_id);
create unique index report_supersedes_uq on radiology.report (supersedes_id);
create unique index report_first_uq on radiology.report (order_id) where supersedes_id is null;
create index on radiology.report (critical_raised_at) where critical_raised_at is not null and acknowledged_at is null;

insert into access.permission (code, description) values
  ('rad.read',    'View imaging orders and signed reports'),
  ('rad.order',   'Order imaging'),
  ('rad.perform', 'Schedule and perform imaging studies'),
  ('rad.report',  'Write and sign radiology reports'),
  ('rad.catalog', 'Maintain the imaging procedure list');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'rad.read'), ('SUPER_ADMIN', 'rad.order'), ('SUPER_ADMIN', 'rad.perform'), ('SUPER_ADMIN', 'rad.report'),
  ('SUPER_ADMIN', 'rad.catalog'),
  ('DOCTOR', 'rad.read'), ('DOCTOR', 'rad.order'),
  ('NURSE', 'rad.read'),
  ('RADIOLOGY_TECH', 'rad.read'), ('RADIOLOGY_TECH', 'rad.perform'),
  ('RADIOLOGIST', 'rad.read'), ('RADIOLOGIST', 'rad.perform'), ('RADIOLOGIST', 'rad.report'), ('RADIOLOGIST', 'rad.catalog')
) as g(role_code, permission_code) on g.role_code = r.code;
