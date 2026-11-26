create schema if not exists clinical;

-- ICD-10 (WHO). Only a small DEMO SUBSET ships here; load the full licensed list with tools/hms.py import-icd10.
create table clinical.icd10 (
  code   text primary key check (code ~ '^[A-Z][0-9]{2}(\.[0-9A-Z]{1,4})?$'),
  title  text not null,
  demo   boolean not null default false
);
create index icd10_title_trgm on clinical.icd10 using gin (lower(title) public.gin_trgm_ops);

insert into clinical.icd10 (code, title, demo) values
  ('A01.0', 'Typhoid fever', true), ('A09', 'Infectious gastroenteritis and colitis, unspecified', true),
  ('A90', 'Dengue fever [classical dengue]', true), ('B54', 'Unspecified malaria', true),
  ('D64.9', 'Anaemia, unspecified', true), ('E03.9', 'Hypothyroidism, unspecified', true),
  ('E11.9', 'Type 2 diabetes mellitus without complications', true), ('E78.5', 'Hyperlipidaemia, unspecified', true),
  ('F41.1', 'Generalized anxiety disorder', true), ('H10.9', 'Conjunctivitis, unspecified', true),
  ('I10', 'Essential (primary) hypertension', true), ('I25.1', 'Atherosclerotic heart disease', true),
  ('J02.9', 'Acute pharyngitis, unspecified', true), ('J06.9', 'Acute upper respiratory infection, unspecified', true),
  ('J18.9', 'Pneumonia, unspecified', true), ('J45.9', 'Asthma, unspecified', true),
  ('K21.9', 'Gastro-oesophageal reflux disease without oesophagitis', true), ('K29.7', 'Gastritis, unspecified', true),
  ('L30.9', 'Dermatitis, unspecified', true), ('M54.5', 'Low back pain', true),
  ('N39.0', 'Urinary tract infection, site not specified', true), ('R50.9', 'Fever, unspecified', true),
  ('R51', 'Headache', true), ('Z00.0', 'General medical examination', true);

-- One OPD visit. Created when the patient checks in; finished by the doctor.
create table clinical.encounter (
  id                uuid primary key,
  patient_id        uuid not null references patient.patient,
  appointment_id    uuid unique references sched.appointment,
  doctor_id         uuid not null references hr.staff,
  facility_id       uuid not null references org.facility,
  type              text not null default 'OPD' check (type in ('OPD', 'EMERGENCY', 'IPD')),
  status            text not null check (status in ('OPEN', 'FINISHED', 'CANCELLED')),
  triage_priority   text check (triage_priority in ('IMMEDIATE', 'URGENT', 'STANDARD')),
  chief_complaint   text,
  follow_up_on      date,
  follow_up_advice  text,
  started_at        timestamptz not null default now(),
  finished_at       timestamptz,
  created_at        timestamptz not null default now(),
  created_by        uuid,
  updated_at        timestamptz not null default now(),
  updated_by        uuid,
  version           bigint not null default 0,
  deleted_at        timestamptz
);
create index on clinical.encounter (facility_id, started_at);
create index on clinical.encounter (patient_id, started_at);
create index on clinical.encounter (doctor_id, started_at);

-- Append-only observations (LOINC mapping in docs/DATA_MODEL.md). Plausibility ranges catch typing errors, not clinical limits.
create table clinical.vital_sign (
  id             uuid primary key,
  encounter_id   uuid not null references clinical.encounter,
  patient_id     uuid not null references patient.patient,
  recorded_at    timestamptz not null default now(),
  recorded_by    uuid not null,
  recorder_name  text not null,
  temperature_c  numeric(4,1) check (temperature_c between 25 and 45),
  pulse_bpm      int check (pulse_bpm between 20 and 250),
  resp_rate      int check (resp_rate between 4 and 80),
  systolic_mmhg  int check (systolic_mmhg between 40 and 300),
  diastolic_mmhg int check (diastolic_mmhg between 20 and 200),
  spo2_pct       int check (spo2_pct between 40 and 100),
  weight_kg      numeric(5,2) check (weight_kg between 0.3 and 400),
  height_cm      numeric(5,1) check (height_cm between 20 and 260),
  check (num_nonnulls(temperature_c, pulse_bpm, resp_rate, systolic_mmhg, diastolic_mmhg, spo2_pct, weight_kg, height_cm) > 0)
);
create index on clinical.vital_sign (encounter_id);
create index on clinical.vital_sign (patient_id, recorded_at);

-- SOAP note. Editable only while DRAFT; a signed note is changed by signing an amendment that supersedes it.
create table clinical.clinical_note (
  id            uuid primary key,
  encounter_id  uuid not null references clinical.encounter,
  patient_id    uuid not null references patient.patient,
  author_id     uuid not null,
  author_name   text not null,
  status        text not null check (status in ('DRAFT', 'SIGNED', 'AMENDED')),
  history       text,
  examination   text,
  assessment    text,
  plan          text,
  amends_id     uuid references clinical.clinical_note,
  signed_at     timestamptz,
  created_at    timestamptz not null default now(),
  created_by    uuid,
  updated_at    timestamptz not null default now(),
  updated_by    uuid,
  version       bigint not null default 0,
  deleted_at    timestamptz
);
create index on clinical.clinical_note (encounter_id);

create table clinical.diagnosis (
  id             uuid primary key,
  encounter_id   uuid not null references clinical.encounter,
  patient_id     uuid not null references patient.patient,
  icd10_code     text not null references clinical.icd10,
  kind           text not null check (kind in ('PROVISIONAL', 'FINAL')),
  is_primary     boolean not null default false,
  status         text not null default 'ACTIVE' check (status in ('ACTIVE', 'ENTERED_IN_ERROR')),
  recorder_name  text not null,
  created_at     timestamptz not null default now(),
  created_by     uuid,
  updated_at     timestamptz not null default now(),
  updated_by     uuid,
  version        bigint not null default 0,
  deleted_at     timestamptz
);
create index on clinical.diagnosis (encounter_id);
create index on clinical.diagnosis (patient_id);

-- Free-text drug lines until the drug master arrives in Phase 3 (then items gain a drug_id).
create table clinical.prescription (
  id                     uuid primary key,
  encounter_id           uuid not null references clinical.encounter,
  patient_id             uuid not null references patient.patient,
  prescriber_name        text not null,
  status                 text not null check (status in ('ACTIVE', 'CANCELLED', 'DISPENSED')),
  notes                  text,
  allergy_override       text,          -- reason given when a line matched a recorded drug allergy
  cancel_reason          text,
  created_at             timestamptz not null default now(),
  created_by             uuid,
  updated_at             timestamptz not null default now(),
  updated_by             uuid,
  version                bigint not null default 0,
  deleted_at             timestamptz
);
create index on clinical.prescription (encounter_id);
create index on clinical.prescription (patient_id);

create table clinical.prescription_item (
  prescription_id  uuid not null references clinical.prescription on delete cascade,
  line_no          int not null,
  drug_name        text not null,
  strength         text,
  form             text not null check (form in ('TABLET', 'CAPSULE', 'SYRUP', 'INJECTION', 'DROPS', 'OINTMENT', 'INHALER', 'OTHER')),
  route            text not null check (route in ('ORAL', 'IV', 'IM', 'SC', 'TOPICAL', 'INHALED', 'EYE', 'EAR', 'NASAL', 'OTHER')),
  dose             text not null,
  frequency        text not null check (frequency in ('OD', 'BD', 'TDS', 'QID', 'HS', 'SOS', 'STAT', 'WEEKLY')),
  duration_days    int not null check (duration_days between 1 and 365),
  instructions     text,
  primary key (prescription_id, line_no)
);

create table clinical.referral (
  id                 uuid primary key,
  encounter_id       uuid not null references clinical.encounter,
  patient_id         uuid not null references patient.patient,
  to_department_id   uuid not null references org.department,
  urgency            text not null check (urgency in ('ROUTINE', 'URGENT')),
  reason             text not null,
  referrer_name      text not null,
  created_at         timestamptz not null default now(),
  created_by         uuid,
  updated_at         timestamptz not null default now(),
  updated_by         uuid,
  version            bigint not null default 0,
  deleted_at         timestamptz
);
create index on clinical.referral (encounter_id);
