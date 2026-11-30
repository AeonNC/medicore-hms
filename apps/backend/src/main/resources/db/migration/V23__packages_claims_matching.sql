-- A fixed price covering listed tariffs.
create table billing.package (
  id          uuid primary key,
  code        text not null unique,
  name        text not null,
  price       numeric(12,2) not null check (price >= 0),
  gst_rate    numeric(5,2) not null check (gst_rate in (0, 5, 12, 18, 28)),
  active      boolean not null default true,
  created_at  timestamptz not null default now(),
  created_by  uuid,
  updated_at  timestamptz not null default now(),
  updated_by  uuid,
  version     bigint not null default 0,
  deleted_at  timestamptz
);
create table billing.package_item (
  package_id  uuid not null references billing.package on delete cascade,
  tariff_id   uuid not null references billing.tariff,
  quantity    int not null check (quantity between 1 and 999),
  primary key (package_id, tariff_id)
);

-- Insurer settlements are receipts like any other.
alter table billing.payment drop constraint payment_mode_check;
alter table billing.payment add constraint payment_mode_check check (mode in ('CASH', 'UPI', 'CARD', 'NET_BANKING', 'INSURANCE'));

-- A non-cash receipt or refund seen on a bank statement. The primary key means each is matched once.
create table billing.reconciliation (
  entry_id            uuid primary key,
  statement_reference text not null,
  matched_by_name     text not null,
  matched_at          timestamptz not null default now()
);

create schema if not exists insurance;

create table insurance.claim (
  id                uuid primary key,
  claim_number      text not null unique,
  patient_id        uuid not null references patient.patient,
  facility_id       uuid not null references org.facility,
  insurer_name      text not null,
  status            text not null check (status in
      ('DRAFT', 'PREAUTH_REQUESTED', 'PREAUTH_APPROVED', 'PREAUTH_REJECTED', 'SUBMITTED', 'APPROVED', 'REJECTED', 'SETTLED')),
  preauth_requested numeric(12,2),
  preauth_approved  numeric(12,2),
  preauth_reference text,
  claimed_amount    numeric(12,2),
  approved_amount   numeric(12,2),
  note              text,
  settlement_reference text,
  created_at        timestamptz not null default now(),
  created_by        uuid,
  updated_at        timestamptz not null default now(),
  updated_by        uuid,
  version           bigint not null default 0,
  deleted_at        timestamptz,
  check (approved_amount is null or approved_amount <= claimed_amount)
);
create index on insurance.claim (facility_id, status);
create index on insurance.claim (patient_id);

create table insurance.claim_bill (
  claim_id  uuid not null references insurance.claim,
  bill_id   uuid not null references billing.bill,
  amount    numeric(12,2) not null,
  live      boolean not null default true,
  primary key (claim_id, bill_id)
);
-- A bill is on at most one claim that has not been rejected.
create unique index claim_bill_live_uq on insurance.claim_bill (bill_id) where live;

insert into access.permission (code, description) values
  ('insurance.read',    'View insurance claims'),
  ('insurance.manage',  'Raise and progress insurance claims'),
  ('billing.reconcile', 'Match receipts to bank statements');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'insurance.read'), ('SUPER_ADMIN', 'insurance.manage'), ('SUPER_ADMIN', 'billing.reconcile'),
  ('CASHIER', 'insurance.read'), ('CASHIER', 'insurance.manage'),
  ('BILLING_SUPERVISOR', 'insurance.read'), ('BILLING_SUPERVISOR', 'insurance.manage'), ('BILLING_SUPERVISOR', 'billing.reconcile'),
  ('HOSPITAL_ADMIN', 'insurance.read')
) as g(role_code, permission_code) on g.role_code = r.code;
