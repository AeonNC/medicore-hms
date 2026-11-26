create schema if not exists billing;

-- Price list. Healthcare services are generally GST-exempt in India, so gst_rate defaults to 0; set it per item where it applies.
create table billing.tariff (
  id             uuid primary key,
  code           text not null unique,
  name           text not null,
  category       text not null check (category in ('REGISTRATION', 'CONSULTATION', 'PROCEDURE', 'OTHER')),
  department_id  uuid references org.department,
  price          numeric(12,2) not null check (price >= 0),
  gst_rate       numeric(5,2) not null default 0 check (gst_rate in (0, 5, 12, 18, 28)),
  active         boolean not null default true,
  created_at     timestamptz not null default now(),
  created_by     uuid,
  updated_at     timestamptz not null default now(),
  updated_by     uuid,
  version        bigint not null default 0,
  deleted_at     timestamptz
);
create index on billing.tariff (category, department_id) where active and deleted_at is null;

-- Gap-free numbers per series and financial year (GST invoices must be consecutive).
create table billing.number_series (
  series      text not null,
  fin_year    text not null,
  last_value  int not null,
  primary key (series, fin_year)
);

create table billing.bill (
  id                uuid primary key,
  bill_number       text unique,                 -- assigned on finalisation
  patient_id        uuid not null references patient.patient,
  encounter_id      uuid references clinical.encounter,
  appointment_id    uuid unique references sched.appointment,
  facility_id       uuid not null references org.facility,
  status            text not null check (status in ('DRAFT', 'FINAL', 'PAID', 'CANCELLED')),
  subtotal          numeric(12,2) not null default 0,
  discount_total    numeric(12,2) not null default 0,
  tax_total         numeric(12,2) not null default 0,
  total             numeric(12,2) not null default 0,
  paid              numeric(12,2) not null default 0,
  finalized_at      timestamptz,
  cancel_reason     text,
  created_at        timestamptz not null default now(),
  created_by        uuid,
  updated_at        timestamptz not null default now(),
  updated_by        uuid,
  version           bigint not null default 0,
  deleted_at        timestamptz,
  check (paid <= total and paid >= 0)
);
create index on billing.bill (patient_id);
create index on billing.bill (facility_id, created_at);

create table billing.bill_item (
  bill_id          uuid not null references billing.bill on delete cascade,
  line_no          int not null,
  tariff_id        uuid references billing.tariff,
  description      text not null,
  quantity         int not null check (quantity between 1 and 999),
  unit_price       numeric(12,2) not null check (unit_price >= 0),
  discount         numeric(12,2) not null default 0 check (discount >= 0),
  discount_reason  text,
  gst_rate         numeric(5,2) not null,
  tax              numeric(12,2) not null,
  amount           numeric(12,2) not null,      -- quantity * unit_price - discount + tax
  primary key (bill_id, line_no),
  check (discount <= quantity * unit_price),
  check (discount = 0 or discount_reason is not null)
);

-- Append-only: a receipt is never edited; refunds (Phase 6) are separate negative entries.
create table billing.payment (
  id              uuid primary key,
  bill_id         uuid not null references billing.bill,
  receipt_number  text not null unique,
  amount          numeric(12,2) not null check (amount > 0),
  mode            text not null check (mode in ('CASH', 'UPI', 'CARD', 'NET_BANKING')),
  reference       text,
  received_by     uuid,
  received_at     timestamptz not null default now(),
  check (mode = 'CASH' or reference is not null)
);
create index on billing.payment (bill_id);
create index on billing.payment (received_at);
