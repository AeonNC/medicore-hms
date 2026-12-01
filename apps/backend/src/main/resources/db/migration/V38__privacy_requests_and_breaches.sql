create schema if not exists privacy;

-- A patient's request about their own data, logged by the data protection officer.
create table privacy.request (
  id               uuid primary key,
  patient_id       uuid references patient.patient,     -- empty for a complaint from someone not yet identified
  kind             text not null check (kind in ('ACCESS', 'CORRECTION', 'ERASURE', 'WITHDRAWAL', 'COMPLAINT')),
  received_on      date not null,
  due_on           date not null,
  details          text,
  status           text not null default 'RECEIVED' check (status in ('RECEIVED', 'IN_PROGRESS', 'COMPLETED', 'REFUSED')),
  outcome_note     text,
  logged_by_name   text not null,
  handled_by_name  text,
  closed_at        timestamptz,
  created_at       timestamptz not null default now()
);
create index on privacy.request (status, due_on);
create index on privacy.request (patient_id);

-- A personal data breach: what happened, who must be told, and when they were.
create table privacy.incident (
  id                 uuid primary key,
  detected_at        timestamptz not null,
  reported_at        timestamptz not null default now(),
  description        text not null,
  data_kinds         text[] not null default '{}',
  people_affected    int check (people_affected >= 0),
  contained          boolean not null default false,
  status             text not null default 'REPORTED' check (status in ('REPORTED', 'ASSESSED', 'CLOSED')),
  notice_required    boolean,
  notice_reason      text,                -- why no notice was needed
  board_notified_at  timestamptz,
  people_notified_at timestamptz,
  close_note         text,
  closed_at          timestamptz,
  reported_by_name   text not null
);
create index on privacy.incident (status, detected_at);

insert into access.role (code, name) values ('DATA_PROTECTION_OFFICER', 'Data protection officer');

insert into access.permission (code, description) values ('privacy.manage', 'Handle patients'' data requests and personal data breaches');

insert into access.role_permission (role_id, permission_code)
select id, 'privacy.manage' from access.role where code in ('SUPER_ADMIN', 'DATA_PROTECTION_OFFICER');
