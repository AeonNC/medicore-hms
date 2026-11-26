create schema if not exists pharmacy;

create table pharmacy.dispense (
  id                uuid primary key,
  dispense_number   text not null unique,
  prescription_id   uuid not null references clinical.prescription,
  patient_id        uuid not null references patient.patient,
  store_id          uuid not null references inventory.store,
  bill_id           uuid references billing.bill,
  pharmacist_name   text not null,
  witness_name      text,
  created_at        timestamptz not null default now(),
  created_by        uuid
);
create index on pharmacy.dispense (prescription_id);
create index on pharmacy.dispense (patient_id);

create table pharmacy.dispense_line (
  dispense_id          uuid not null references pharmacy.dispense,
  line_no              int not null,
  prescription_line    int not null,
  item_id              uuid not null references inventory.item,
  batch_id             uuid not null references inventory.batch,
  quantity             int not null check (quantity > 0),
  returned             int not null default 0 check (returned >= 0),
  unit_mrp             numeric(12,2) not null,
  substitution_reason  text,
  primary key (dispense_id, line_no),
  check (returned <= quantity)
);

-- The controlled-drug register is the stock ledger restricted to NDPS / Schedule X items.
create view pharmacy.controlled_register as
select l.*, i.name as item_name, i.schedule
from inventory.stock_ledger l join inventory.item i on i.id = l.item_id
where i.schedule in ('NDPS', 'X');
