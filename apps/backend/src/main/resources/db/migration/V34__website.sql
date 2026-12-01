create schema if not exists website;

-- A lead from the public website. Reception confirms it by phone; it is not a patient record.
create table website.appointment_request (
  id               uuid primary key,
  name             text not null,
  phone_enc        text not null,
  service          text,
  preferred_date   date,
  message_enc      text,
  notice_version   text not null,        -- which privacy notice the consent was given to
  consented_at     timestamptz not null default now(),
  status           text not null default 'NEW' check (status in ('NEW', 'CONTACTED', 'CLOSED', 'SPAM')),
  handled_by_name  text,
  handled_at       timestamptz
);
create index on website.appointment_request (status, consented_at);

-- Counts only: no visitor, address or cookie is stored.
create table website.daily_count (
  day    date not null,
  page   text not null,
  event  text not null,
  total  bigint not null default 0,
  primary key (day, page, event)
);

insert into access.permission (code, description) values ('enquiry.manage', 'Read and follow up requests from the public website');

insert into access.role_permission (role_id, permission_code)
select id, 'enquiry.manage' from access.role where code in ('SUPER_ADMIN', 'HOSPITAL_ADMIN', 'RECEPTIONIST');
