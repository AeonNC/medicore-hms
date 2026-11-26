create schema if not exists hr;

create table hr.staff (
  id                   uuid primary key,
  user_id              uuid unique references iam.user_account,
  employee_code        text not null unique,
  full_name            text not null,
  staff_type           text not null check (staff_type in ('DOCTOR', 'NURSE', 'TECHNICIAN', 'PHARMACIST', 'ADMINISTRATIVE', 'SUPPORT')),
  facility_id          uuid not null references org.facility,
  department_id        uuid references org.department,
  specialization       text,             -- doctors
  qualification        text,
  registration_number  text,             -- medical / nursing council registration
  active               boolean not null default true,
  created_at           timestamptz not null default now(),
  created_by           uuid,
  updated_at           timestamptz not null default now(),
  updated_by           uuid,
  version              bigint not null default 0,
  deleted_at           timestamptz
);
create index on hr.staff (facility_id, staff_type);
create index on hr.staff (department_id);

create table org.ward (
  id             uuid primary key,
  facility_id    uuid not null references org.facility,
  department_id  uuid references org.department,
  code           text not null,
  name           text not null,
  type           text not null check (type in ('GENERAL', 'PRIVATE', 'SEMI_PRIVATE', 'ICU', 'HDU', 'NICU', 'EMERGENCY', 'DAY_CARE')),
  created_at     timestamptz not null default now(),
  created_by     uuid,
  updated_at     timestamptz not null default now(),
  updated_by     uuid,
  version        bigint not null default 0,
  deleted_at     timestamptz
);
create unique index ward_code_uq on org.ward (facility_id, code) where deleted_at is null;
create index on org.ward (department_id);

create table org.bed (
  id          uuid primary key,
  ward_id     uuid not null references org.ward,
  room        text,                       -- room number/label within the ward
  code        text not null,
  status      text not null default 'AVAILABLE' check (status in ('AVAILABLE', 'OCCUPIED', 'RESERVED', 'CLEANING', 'MAINTENANCE')),
  created_at  timestamptz not null default now(),
  created_by  uuid,
  updated_at  timestamptz not null default now(),
  updated_by  uuid,
  version     bigint not null default 0,
  deleted_at  timestamptz
);
create unique index bed_code_uq on org.bed (ward_id, code) where deleted_at is null;
