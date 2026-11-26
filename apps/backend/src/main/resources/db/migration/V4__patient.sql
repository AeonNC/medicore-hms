create extension if not exists pg_trgm;
create schema if not exists patient;

create sequence patient.mrn_seq;

-- Phone, e-mail and identifiers are stored AES-GCM encrypted (`*_enc`); `*_hash` is an HMAC blind index
-- that allows exact-match search without decrypting. Names stay plaintext for fuzzy (trigram) search.
create table patient.patient (
  id                  uuid primary key,
  mrn                 text not null unique,
  given_name          text not null,
  family_name         text,
  search_name         text generated always as (lower(given_name || ' ' || coalesce(family_name, ''))) stored,
  sex                 text not null check (sex in ('MALE', 'FEMALE', 'OTHER', 'UNKNOWN')),
  date_of_birth       date,
  dob_estimated       boolean not null default false,
  phone_enc           text,
  phone_hash          text,
  email_enc           text,
  address_line        text,
  city                text,
  state               text,
  pincode             text check (pincode ~ '^[1-9][0-9]{5}$'),
  facility_id         uuid not null references org.facility,
  restricted          boolean not null default false,   -- sensitive record: needs patient.read.restricted or break-glass
  notice_version      text not null,                    -- privacy notice shown at registration (DPDP)
  created_at          timestamptz not null default now(),
  created_by          uuid,
  updated_at          timestamptz not null default now(),
  updated_by          uuid,
  version             bigint not null default 0,
  deleted_at          timestamptz
);
create index patient_search_name_trgm on patient.patient using gin (search_name gin_trgm_ops) where deleted_at is null;
create index on patient.patient (phone_hash) where deleted_at is null;

create table patient.patient_identifier (
  patient_id  uuid not null references patient.patient on delete cascade,
  type        text not null check (type in ('ABHA_NUMBER', 'ABHA_ADDRESS', 'AADHAAR_LAST4', 'PASSPORT', 'VOTER_ID', 'PAN', 'OTHER')),
  value_enc   text not null,
  value_hash  text not null
);
create index on patient.patient_identifier (patient_id);
create index on patient.patient_identifier (value_hash);
create unique index patient_abha_uq on patient.patient_identifier (type, value_hash) where type in ('ABHA_NUMBER', 'ABHA_ADDRESS');

create table patient.emergency_contact (
  patient_id    uuid not null references patient.patient on delete cascade,
  name          text not null,
  relationship  text not null,
  phone_enc     text not null
);
create index on patient.emergency_contact (patient_id);

create table patient.insurance_policy (
  patient_id      uuid not null references patient.patient on delete cascade,
  scheme          text not null check (scheme in ('PMJAY', 'CGHS', 'ECHS', 'ESIC', 'STATE_SCHEME', 'PRIVATE', 'CORPORATE')),
  payer_name      text not null,
  policy_no_enc   text not null,
  valid_until     date
);
create index on patient.insurance_policy (patient_id);

create table patient.allergy (
  id          uuid primary key,
  patient_id  uuid not null references patient.patient,
  substance   text not null,
  category    text not null check (category in ('DRUG', 'FOOD', 'ENVIRONMENT', 'OTHER')),
  severity    text not null check (severity in ('MILD', 'MODERATE', 'SEVERE')),
  reaction    text,
  active      boolean not null default true,
  created_at  timestamptz not null default now(),
  created_by  uuid,
  updated_at  timestamptz not null default now(),
  updated_by  uuid,
  version     bigint not null default 0,
  deleted_at  timestamptz
);
create index on patient.allergy (patient_id);

-- Consent for purposes beyond treatment (treatment and emergencies are legitimate uses under DPDP).
create table patient.consent (
  id              uuid primary key,
  patient_id      uuid not null references patient.patient,
  purpose         text not null check (purpose in ('ABDM_SHARING', 'RESEARCH', 'SMS_WHATSAPP', 'TELECONSULTATION')),
  granted         boolean not null,
  notice_version  text not null,
  evidence        text not null,      -- how it was captured, e.g. 'Signed form', 'Verbal, witnessed by nurse'
  withdrawn_at    timestamptz,
  created_at      timestamptz not null default now(),
  created_by      uuid,
  updated_at      timestamptz not null default now(),
  updated_by      uuid,
  version         bigint not null default 0,
  deleted_at      timestamptz
);
create index on patient.consent (patient_id);

create table patient.document (
  id            uuid primary key,
  patient_id    uuid not null references patient.patient,
  title         text not null,
  category      text not null check (category in ('ID_PROOF', 'INSURANCE', 'REFERRAL', 'REPORT', 'CONSENT_FORM', 'OTHER')),
  content_type  text not null,
  size_bytes    int not null check (size_bytes between 1 and 10485760),
  sha256        text not null,
  content       bytea not null,   -- behind a storage port; move to object storage when volume demands it
  created_at    timestamptz not null default now(),
  created_by    uuid,
  deleted_at    timestamptz
);
create index on patient.document (patient_id);

create table patient.break_glass (
  id           uuid primary key,
  patient_id   uuid not null references patient.patient,
  user_id      uuid not null references iam.user_account,
  reason_code  text not null check (reason_code in ('EMERGENCY_CARE', 'CONTINUITY_OF_CARE', 'PATIENT_REQUEST', 'OTHER')),
  reason       text not null,
  expires_at   timestamptz not null,
  created_at   timestamptz not null default now()
);
create index on patient.break_glass (patient_id, user_id, expires_at);
