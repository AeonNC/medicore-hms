alter table inpatient.admission drop constraint admission_status_check;
alter table inpatient.admission add constraint admission_status_check check (status in ('ADMITTED', 'DISCHARGED', 'CANCELLED'));
alter table inpatient.admission add column cancel_reason text;

-- Who stood by when a controlled drug was given.
alter table inpatient.medication_administration add column witness_id uuid, add column witness_name text;

-- Append-only, like the medication record.
create table inpatient.nursing_note (
  id            uuid primary key,
  admission_id  uuid not null references inpatient.admission,
  text          text not null,
  by_name       text not null,
  written_at    timestamptz not null default now()
);
create index on inpatient.nursing_note (admission_id, written_at);

create table inpatient.fluid_entry (
  id             uuid primary key,
  admission_id   uuid not null references inpatient.admission,
  direction      text not null check (direction in ('IN', 'OUT')),
  kind           text not null,
  volume_ml      int not null check (volume_ml between 1 and 5000),
  by_name        text not null,
  recorded_at    timestamptz not null default now(),
  struck_reason  text,
  struck_by_name text
);
create index on inpatient.fluid_entry (admission_id, recorded_at);
