create schema if not exists lab;

create table lab.test (
  id            uuid primary key,
  code          text not null,
  name          text not null,
  specimen      text not null check (specimen in ('BLOOD', 'URINE', 'STOOL', 'SWAB', 'SPUTUM', 'OTHER')),
  unit          text,                      -- set for numeric tests
  ref_low       numeric(12, 3),
  ref_high      numeric(12, 3),
  critical_low  numeric(12, 3),
  critical_high numeric(12, 3),
  price         numeric(12, 2) not null check (price >= 0),
  gst_rate      numeric(4, 2) not null,
  active        boolean not null default true,
  created_at    timestamptz not null default now(),
  created_by    uuid,
  updated_at    timestamptz not null default now(),
  updated_by    uuid,
  version       bigint not null default 0,
  deleted_at    timestamptz,
  check (ref_low is null or ref_high is null or ref_low <= ref_high)
);
create unique index lab_test_code_uq on lab.test (code) where deleted_at is null;

-- One specimen from one patient. The sample number (the barcode) is given at collection.
create table lab.lab_order (
  id              uuid primary key,
  order_number    text not null unique,
  sample_number   text unique,
  patient_id      uuid not null references patient.patient,
  encounter_id    uuid not null references clinical.encounter,
  facility_id     uuid not null references org.facility,
  specimen        text not null,
  priority        text not null check (priority in ('ROUTINE', 'URGENT')),
  status          text not null check (status in ('ORDERED', 'COLLECTED', 'RECEIVED', 'RESULTED', 'VALIDATED', 'CANCELLED')),
  ordered_by_name text not null,
  collected_at    timestamptz,
  collected_by_name text,
  received_at     timestamptz,
  cancel_reason   text,
  bill_id         uuid,
  created_at      timestamptz not null default now(),
  created_by      uuid,
  updated_at      timestamptz not null default now(),
  updated_by      uuid,
  version         bigint not null default 0,
  deleted_at      timestamptz
);
create index on lab.lab_order (facility_id, status);
create index on lab.lab_order (patient_id);
create index on lab.lab_order (encounter_id);

-- The test as it was defined when ordered, so a later catalog change does not rewrite old reports.
create table lab.order_item (
  id            uuid primary key,
  order_id      uuid not null references lab.lab_order,
  test_id       uuid not null references lab.test,
  name          text not null,
  unit          text,
  ref_low       numeric(12, 3),
  ref_high      numeric(12, 3),
  critical_low  numeric(12, 3),
  critical_high numeric(12, 3),
  price         numeric(12, 2) not null,
  gst_rate      numeric(4, 2) not null,
  created_at    timestamptz not null default now(),
  created_by    uuid,
  updated_at    timestamptz not null default now(),
  updated_by    uuid,
  version       bigint not null default 0,
  deleted_at    timestamptz,
  unique (order_id, test_id)
);

-- Append-only: a correction is a new row pointing at the one it replaces. Only the validation columns are ever set later.
create table lab.result (
  id                uuid primary key,
  item_id           uuid not null references lab.order_item,
  value             text not null,
  flag              text check (flag in ('NORMAL', 'LOW', 'HIGH', 'CRITICAL')),
  entered_by_name   text not null,
  entered_at        timestamptz not null default now(),
  validated_by_name text,
  validated_at      timestamptz,
  supersedes_id     uuid references lab.result,
  correction_reason text,
  created_at        timestamptz not null default now(),
  created_by        uuid,
  updated_at        timestamptz not null default now(),
  updated_by        uuid,
  version           bigint not null default 0,
  deleted_at        timestamptz
);
create index on lab.result (item_id);
-- One chain of corrections per item: two people cannot both replace the same result.
create unique index result_supersedes_uq on lab.result (supersedes_id);
create unique index result_first_uq on lab.result (item_id) where supersedes_id is null;

create table lab.critical_alert (
  id                    uuid primary key,
  order_id              uuid not null references lab.lab_order,
  result_id             uuid not null references lab.result,
  test_name             text not null,
  raised_at             timestamptz not null default now(),
  acknowledged_by_name  text,
  acknowledged_at       timestamptz,
  note                  text,
  created_at            timestamptz not null default now(),
  created_by            uuid,
  updated_at            timestamptz not null default now(),
  updated_by            uuid,
  version               bigint not null default 0,
  deleted_at            timestamptz
);
create index on lab.critical_alert (order_id);
create index on lab.critical_alert (raised_at) where acknowledged_at is null;

insert into access.permission (code, description) values
  ('lab.read',     'View lab orders and validated results'),
  ('lab.order',    'Order laboratory tests'),
  ('lab.collect',  'Collect samples'),
  ('lab.result',   'Receive samples and enter results'),
  ('lab.validate', 'Validate laboratory results'),
  ('lab.catalog',  'Maintain the laboratory test catalog');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'lab.read'), ('SUPER_ADMIN', 'lab.order'), ('SUPER_ADMIN', 'lab.collect'), ('SUPER_ADMIN', 'lab.result'),
  ('SUPER_ADMIN', 'lab.validate'), ('SUPER_ADMIN', 'lab.catalog'),
  ('DOCTOR', 'lab.read'), ('DOCTOR', 'lab.order'),
  ('NURSE', 'lab.read'), ('NURSE', 'lab.collect'),
  ('LAB_TECH', 'lab.read'), ('LAB_TECH', 'lab.collect'), ('LAB_TECH', 'lab.result'),
  ('PATHOLOGIST', 'lab.read'), ('PATHOLOGIST', 'lab.result'), ('PATHOLOGIST', 'lab.validate'), ('PATHOLOGIST', 'lab.catalog')
) as g(role_code, permission_code) on g.role_code = r.code;
