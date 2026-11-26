-- Shared building blocks used by several modules.
create schema if not exists core;

-- Consecutive document numbers per series and financial year (invoices, receipts, POs, GRNs, dispenses).
create table core.number_series (
  series      text not null,
  fin_year    text not null,
  last_value  int not null,
  primary key (series, fin_year)
);
insert into core.number_series select series, fin_year, last_value from billing.number_series;
drop table billing.number_series;

-- Trigger function for append-only tables (stock ledger and similar).
create function core.forbid_change() returns trigger
language plpgsql as $$
begin
  raise exception '%.% is append-only', tg_table_schema, tg_table_name using errcode = 'insufficient_privilege';
end $$;

-- Prescriptions can now be dispensed in parts.
alter table clinical.prescription drop constraint prescription_status_check;
alter table clinical.prescription add constraint prescription_status_check
  check (status in ('ACTIVE', 'PARTIALLY_DISPENSED', 'DISPENSED', 'CANCELLED'));
