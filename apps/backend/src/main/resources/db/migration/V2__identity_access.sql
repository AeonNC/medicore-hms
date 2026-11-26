create table iam.user_account (
  id              uuid primary key,
  username        text not null,
  display_name    text not null,
  password_hash   text not null,               -- Argon2id, never plaintext
  facility_id     uuid references org.facility,
  active          boolean not null default true,
  failed_attempts int not null default 0,
  locked_until    timestamptz,
  last_login_at   timestamptz,
  created_at      timestamptz not null default now(),
  created_by      uuid,
  updated_at      timestamptz not null default now(),
  updated_by      uuid,
  version         bigint not null default 0,
  deleted_at      timestamptz
);
create unique index user_account_username_uq on iam.user_account (lower(username)) where deleted_at is null;
create index on iam.user_account (facility_id);

-- Opaque refresh tokens, stored only as SHA-256 hashes. A family is one login session;
-- presenting an already-used token revokes the whole family (theft detection).
create table iam.refresh_token (
  id          uuid primary key,
  user_id     uuid not null references iam.user_account,
  family_id   uuid not null,
  token_hash  text not null unique,
  expires_at  timestamptz not null,
  used_at     timestamptz,
  revoked_at  timestamptz,
  created_at  timestamptz not null default now(),
  version     bigint not null default 0
);
create index on iam.refresh_token (family_id);
create index on iam.refresh_token (user_id);

create table access.permission (
  code        text primary key,
  description text not null
);

create table access.role (
  id          uuid primary key default gen_random_uuid(),
  code        text not null unique,
  name        text not null,
  description text,
  created_at  timestamptz not null default now()
);

create table access.role_permission (
  role_id         uuid not null references access.role on delete cascade,
  permission_code text not null references access.permission,
  primary key (role_id, permission_code)
);
create index on access.role_permission (permission_code);

-- Role grant, optionally scoped to one facility (null = all facilities of the hospital).
create table access.user_role (
  id          uuid primary key,
  user_id     uuid not null references iam.user_account,
  role_id     uuid not null references access.role,
  facility_id uuid references org.facility,
  created_at  timestamptz not null default now(),
  created_by  uuid,
  updated_at  timestamptz not null default now(),
  updated_by  uuid,
  version     bigint not null default 0,
  deleted_at  timestamptz
);
create unique index user_role_uq on access.user_role (user_id, role_id, coalesce(facility_id, '00000000-0000-0000-0000-000000000000'))
  where deleted_at is null;
create index on access.user_role (role_id);

-- Reference configuration (not demo data). Later phases add permissions in their own migrations.
insert into access.permission (code, description) values
  ('org.read',    'View facilities and departments'),
  ('org.manage',  'Create and change facilities and departments'),
  ('user.read',   'View staff user accounts'),
  ('user.manage', 'Create and deactivate user accounts'),
  ('role.read',   'View roles and permissions'),
  ('role.assign', 'Assign roles to users'),
  ('audit.read',  'View and verify the audit log');

insert into access.role (code, name) values
  ('SUPER_ADMIN', 'Super administrator'),
  ('HOSPITAL_ADMIN', 'Hospital administrator'),
  ('HR_MANAGER', 'HR manager'),
  ('AUDITOR', 'Auditor'),
  ('RECEPTIONIST', 'Receptionist'),
  ('DOCTOR', 'Doctor'),
  ('NURSE', 'Nurse'),
  ('LAB_TECH', 'Lab technician'),
  ('PATHOLOGIST', 'Pathologist'),
  ('RADIOLOGY_TECH', 'Radiology technician'),
  ('RADIOLOGIST', 'Radiologist'),
  ('PHARMACIST', 'Pharmacist'),
  ('CASHIER', 'Cashier'),
  ('BILLING_SUPERVISOR', 'Billing supervisor'),
  ('STORE_MANAGER', 'Store manager');

insert into access.role_permission (role_id, permission_code)
select r.id, p.code
from access.role r
join access.permission p on case r.code
  when 'SUPER_ADMIN'    then true
  when 'HOSPITAL_ADMIN' then p.code <> 'audit.read'   -- admins do not audit themselves
  when 'HR_MANAGER'     then p.code in ('org.read', 'user.read', 'user.manage', 'role.read', 'role.assign')
  when 'AUDITOR'        then p.code in ('org.read', 'user.read', 'role.read', 'audit.read')
  else p.code = 'org.read'
end;
