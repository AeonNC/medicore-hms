create schema if not exists integration;

-- What the stand-ins would have sent. Real adapters will send from this list.
create table integration.message (
  id             uuid primary key,
  channel        text not null check (channel in ('SMS', 'WHATSAPP', 'EMAIL', 'HL7')),
  patient_id     uuid references patient.patient,
  recipient_enc  text not null,
  body_enc       text not null,
  purpose        text not null,
  secret         boolean not null default false,   -- sign-in codes: never shown to staff
  status         text not null default 'RECORDED',
  created_at     timestamptz not null default now()
);
create index on integration.message (created_at);

create table integration.payment_intent (
  id          uuid primary key,
  bill_id     uuid not null references billing.bill,
  patient_id  uuid not null references patient.patient,
  amount      numeric(12,2) not null check (amount > 0),
  -- REVIEW: the money was taken but the bill could not receive it; a person has to sort it out.
  status      text not null default 'CREATED' check (status in ('CREATED', 'PAID', 'REVIEW', 'FAILED')),
  created_at  timestamptz not null default now(),
  settled_at  timestamptz
);
create index on integration.payment_intent (bill_id);

alter table billing.payment drop constraint payment_mode_check;
alter table billing.payment add constraint payment_mode_check
  check (mode in ('CASH', 'UPI', 'CARD', 'NET_BANKING', 'INSURANCE', 'ONLINE'));

insert into access.permission (code, description) values
  ('integration.view',   'See messages and results sent to outside services'),
  ('integration.export', 'Export a patient record for sharing');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'integration.view'), ('HOSPITAL_ADMIN', 'integration.view'),
  ('SUPER_ADMIN', 'integration.export'), ('DOCTOR', 'integration.export')
) as g(role_code, permission_code) on g.role_code = r.code;
