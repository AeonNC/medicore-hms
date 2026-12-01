alter table inventory.stock_ledger drop constraint stock_ledger_movement_check;
alter table inventory.stock_ledger add constraint stock_ledger_movement_check
  check (movement in ('OPENING', 'GRN_IN', 'TRANSFER_IN', 'TRANSFER_OUT', 'DISPENSE_OUT', 'RETURN_IN', 'WASTAGE_OUT',
                      'SUPPLIER_RETURN_OUT'));

create table inventory.supplier_return (
  id               uuid primary key,
  return_number    text not null unique,
  supplier_id      uuid not null references inventory.supplier,
  store_id         uuid not null references inventory.store,
  reason           text not null,
  value            numeric(12,2) not null,      -- at purchase price, to check the credit note against
  returned_by_name text not null,
  returned_at      timestamptz not null default now()
);
create index on inventory.supplier_return (store_id, returned_at);

create table inventory.supplier_return_line (
  return_id uuid not null references inventory.supplier_return,
  batch_id  uuid not null references inventory.batch,
  quantity  int not null check (quantity > 0),
  primary key (return_id, batch_id)
);

create schema if not exists asset;

create table asset.asset (
  id               uuid primary key,
  tag              text not null unique,
  facility_id      uuid not null references org.facility,
  name             text not null,
  category         text not null check (category in ('EQUIPMENT', 'FURNITURE', 'IT', 'VEHICLE', 'OTHER')),
  location         text,
  serial_number    text,
  purchased_on     date,
  cost             numeric(12,2) check (cost >= 0),
  warranty_until   date,
  next_service_due date,
  status           text not null check (status in ('IN_USE', 'UNDER_REPAIR', 'RETIRED')),
  created_at       timestamptz not null default now(),
  created_by       uuid,
  updated_at       timestamptz not null default now(),
  updated_by       uuid,
  version          bigint not null default 0,
  deleted_at       timestamptz
);
create index on asset.asset (facility_id, status);

-- Append-only history.
create table asset.asset_event (
  id          uuid primary key,
  asset_id    uuid not null references asset.asset,
  type        text not null check (type in ('SERVICE', 'REPAIR', 'MOVE', 'RETIRE')),
  note        text not null,
  by_name     text not null,
  happened_at timestamptz not null default now()
);
create index on asset.asset_event (asset_id, happened_at);

insert into access.permission (code, description) values
  ('asset.read',   'View the asset register'),
  ('asset.manage', 'Maintain the asset register');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'asset.read'), ('SUPER_ADMIN', 'asset.manage'),
  ('STORE_MANAGER', 'asset.read'), ('STORE_MANAGER', 'asset.manage'),
  ('HOSPITAL_ADMIN', 'asset.read')
) as g(role_code, permission_code) on g.role_code = r.code;
