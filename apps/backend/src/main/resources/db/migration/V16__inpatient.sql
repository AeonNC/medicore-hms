create schema if not exists inpatient;

-- One stay in hospital. Clinical content (vitals, rounds notes, diagnoses, prescriptions) lives on its IPD encounter.
create table inpatient.admission (
  id                uuid primary key,
  admission_number  text not null unique,
  patient_id        uuid not null references patient.patient,
  encounter_id      uuid not null unique references clinical.encounter,
  facility_id       uuid not null references org.facility,
  doctor_id         uuid not null references hr.staff,
  bed_id            uuid not null references org.bed,
  status            text not null check (status in ('ADMITTED', 'DISCHARGED')),
  reason            text not null,
  admitted_at       timestamptz not null default now(),
  discharged_at     timestamptz,
  created_at        timestamptz not null default now(),
  created_by        uuid,
  updated_at        timestamptz not null default now(),
  updated_by        uuid,
  version           bigint not null default 0,
  deleted_at        timestamptz
);
-- A bed holds one inpatient, and a patient occupies one bed, whatever races the application loses.
create unique index admission_bed_uq on inpatient.admission (bed_id) where status = 'ADMITTED' and deleted_at is null;
create unique index admission_patient_uq on inpatient.admission (patient_id) where status = 'ADMITTED' and deleted_at is null;
create index on inpatient.admission (facility_id, status);
create index on inpatient.admission (patient_id, admitted_at);

-- Where the patient lay and when; the open row (to_at null) is the current bed.
create table inpatient.bed_stay (
  id             uuid primary key,
  admission_id   uuid not null references inpatient.admission,
  bed_id         uuid not null references org.bed,
  from_at        timestamptz not null default now(),
  to_at          timestamptz,
  reason         text,
  moved_by_name  text not null
);
create index on inpatient.bed_stay (admission_id);

create table inpatient.discharge_summary (
  id                      uuid primary key,
  admission_id            uuid not null unique references inpatient.admission,
  outcome                 text check (outcome in ('ROUTINE', 'AGAINST_ADVICE', 'REFERRED', 'DECEASED')),
  diagnosis_summary       text,
  course_in_hospital      text,
  condition_at_discharge  text,
  advice                  text,
  follow_up_on            date,
  signed_by_name          text,
  signed_at               timestamptz,
  created_at              timestamptz not null default now(),
  created_by              uuid,
  updated_at              timestamptz not null default now(),
  updated_by              uuid,
  version                 bigint not null default 0,
  deleted_at              timestamptz
);

-- Medication administration record (MAR). Append-only: a wrong entry is cancelled by a row in medication_error.
create table inpatient.medication_administration (
  id               uuid primary key,
  admission_id     uuid not null references inpatient.admission,
  prescription_id  uuid not null references clinical.prescription,
  line_no          int not null,
  drug_name        text not null,   -- snapshot of what was ordered
  dose             text not null,
  route            text not null,
  status           text not null check (status in ('GIVEN', 'HELD', 'REFUSED', 'NOT_AVAILABLE')),
  note             text,
  administered_at  timestamptz not null default now(),
  nurse_id         uuid not null,
  nurse_name       text not null
);
create index on inpatient.medication_administration (admission_id, administered_at);
create index on inpatient.medication_administration (prescription_id, line_no);

create table inpatient.medication_error (
  administration_id  uuid primary key references inpatient.medication_administration,
  reason             text not null,
  recorded_at        timestamptz not null default now(),
  recorded_by_name   text not null
);

create trigger medication_administration_append_only before update or delete on inpatient.medication_administration
  for each row execute function core.forbid_change();
create trigger medication_administration_no_truncate before truncate on inpatient.medication_administration
  for each statement execute function core.forbid_change();
create trigger medication_error_append_only before update or delete on inpatient.medication_error
  for each row execute function core.forbid_change();
create trigger medication_error_no_truncate before truncate on inpatient.medication_error
  for each statement execute function core.forbid_change();
