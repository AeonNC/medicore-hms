create schema if not exists registry;

create table registry.event (
  id                 uuid primary key,
  facility_id        uuid not null references org.facility,
  kind               text not null check (kind in ('BIRTH', 'DEATH')),
  status             text not null default 'DRAFT' check (status in ('DRAFT', 'REGISTERED', 'SUPERSEDED', 'CANCELLED')),
  number             text unique,
  patient_id         uuid references patient.patient,   -- the mother for a birth, the person for a death
  details            jsonb not null,
  corrects_id        uuid references registry.event,
  correction_reason  text,
  cancel_reason      text,
  entered_by         uuid not null,
  entered_by_name    text not null,
  entered_at         timestamptz not null default now(),
  verified_by_name   text,
  registered_at      timestamptz,
  check ((status in ('REGISTERED', 'SUPERSEDED')) = (number is not null))
);
create index on registry.event (facility_id, kind, entered_at);
create unique index one_open_correction on registry.event (corrects_id) where status = 'DRAFT';
create unique index one_death_per_person on registry.event (patient_id) where kind = 'DEATH' and status = 'REGISTERED';

-- Entries are corrected by new entries: nothing is deleted, and a registered one only ever becomes superseded.
create function registry.protect() returns trigger language plpgsql as $$
begin
  if tg_op = 'DELETE' then
    raise exception 'birth and death records are never deleted';
  end if;
  if old.status in ('SUPERSEDED', 'CANCELLED')
     or (old.status = 'REGISTERED' and (new.status <> 'SUPERSEDED' or to_jsonb(new) - 'status' <> to_jsonb(old) - 'status')) then
    raise exception 'a closed record cannot change';
  end if;
  return new;
end $$;
create trigger event_protected before update or delete on registry.event for each row execute function registry.protect();

insert into access.role (code, name) values ('MEDICAL_RECORDS', 'Medical records officer');

insert into access.permission (code, description) values
  ('records.write',  'Draft and correct birth and death records'),
  ('records.verify', 'Verify and register birth and death records');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'records.write'), ('SUPER_ADMIN', 'records.verify'), ('DOCTOR', 'records.write'),
  ('MEDICAL_RECORDS', 'records.write'), ('MEDICAL_RECORDS', 'records.verify'), ('MEDICAL_RECORDS', 'org.read'),
  ('MEDICAL_RECORDS', 'patient.read')
) as g(role_code, permission_code) on g.role_code = r.code
on conflict do nothing;
