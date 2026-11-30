-- Ward tariff: what one night in this ward costs. Null = not priced yet.
alter table org.ward
  add column daily_rate numeric(12,2) check (daily_rate >= 0),
  add column gst_rate   numeric(5,2) not null default 0 check (gst_rate in (0, 5, 12, 18, 28));

-- Which nights of a stay are on which bill, so a night is never billed twice.
create table inpatient.bed_charge (
  admission_id uuid not null references inpatient.admission,
  night        date not null,
  bill_id      uuid not null references billing.bill,
  primary key (admission_id, night)
);

alter table billing.bill
  add column refunded numeric(12,2) not null default 0,
  add constraint bill_refunded_within_paid check (refunded >= 0 and refunded <= paid);

-- Append-only, like receipts.
create table billing.refund (
  id               uuid primary key,
  bill_id          uuid not null references billing.bill,
  refund_number    text not null unique,
  amount           numeric(12,2) not null check (amount > 0),
  mode             text not null check (mode in ('CASH', 'UPI', 'CARD', 'NET_BANKING')),
  reference        text,
  reason           text not null,
  refunded_by      uuid,
  refunded_by_name text not null,
  refunded_at      timestamptz not null default now(),
  check (mode = 'CASH' or reference is not null)
);
create index on billing.refund (bill_id);
create index on billing.refund (refunded_at);

insert into access.permission (code, description) values ('billing.refund', 'Refund money already received');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'billing.refund'), ('BILLING_SUPERVISOR', 'billing.refund'),
  ('CASHIER', 'admission.read'), ('BILLING_SUPERVISOR', 'admission.read')
) as g(role_code, permission_code) on g.role_code = r.code
on conflict do nothing;
