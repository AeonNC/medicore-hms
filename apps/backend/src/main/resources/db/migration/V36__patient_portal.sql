create schema if not exists portal;

create table portal.account (
  patient_id     uuid primary key references patient.patient,
  password_hash  text,                           -- null until the patient first signs in
  active         boolean not null default true,  -- reception can switch it off
  failed         int not null default 0,
  locked_until   timestamptz,
  created_at     timestamptz not null default now(),
  last_login_at  timestamptz
);

-- One-time codes, kept only as hashes: a desk code (INVITE) or a code sent by SMS.
create table portal.code (
  id          uuid primary key,
  patient_id  uuid not null references patient.patient,
  kind        text not null check (kind in ('INVITE', 'SMS')),
  code_hash   text not null,
  expires_at  timestamptz not null,
  used_at     timestamptz,
  created_at  timestamptz not null default now()
);
create index on portal.code (patient_id, kind, created_at);

insert into access.permission (code, description) values ('portal.invite', 'Give a patient access to the patient portal');

insert into access.role_permission (role_id, permission_code)
select id, 'portal.invite' from access.role where code in ('SUPER_ADMIN', 'HOSPITAL_ADMIN', 'RECEPTIONIST');
