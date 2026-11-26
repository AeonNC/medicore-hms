create schema if not exists inventory;

-- One item master for drugs and consumables. Drug-only fields are null for consumables.
create table inventory.item (
  id             uuid primary key,
  code           text not null unique,
  kind           text not null check (kind in ('DRUG', 'CONSUMABLE')),
  name           text not null,                 -- brand or item name as printed on the pack
  generic_name   text,                          -- drugs: INN / generic, used to match prescriptions
  form           text check (form in ('TABLET', 'CAPSULE', 'SYRUP', 'INJECTION', 'DROPS', 'OINTMENT', 'INHALER', 'OTHER')),
  strength       text,
  unit           text not null check (unit in ('TAB', 'CAP', 'ML', 'VIAL', 'AMP', 'BOTTLE', 'TUBE', 'SACHET', 'PIECE', 'BOX')),
  hsn_code       text check (hsn_code ~ '^[0-9]{4,8}$'),
  gst_rate       numeric(5,2) not null default 0 check (gst_rate in (0, 5, 12, 18, 28)),
  schedule       text not null default 'NONE' check (schedule in ('NONE', 'OTC', 'H', 'H1', 'X', 'NDPS')),
  reorder_level  int not null default 0 check (reorder_level >= 0),
  active         boolean not null default true,
  created_at     timestamptz not null default now(),
  created_by     uuid,
  updated_at     timestamptz not null default now(),
  updated_by     uuid,
  version        bigint not null default 0,
  deleted_at     timestamptz,
  check (kind = 'CONSUMABLE' or generic_name is not null)
);
create index item_name_trgm on inventory.item using gin (lower(name || ' ' || coalesce(generic_name, '')) public.gin_trgm_ops);

create table inventory.supplier (
  id          uuid primary key,
  name        text not null,
  gstin       text check (gstin ~ '^[0-9]{2}[A-Z0-9]{13}$'),
  phone       text,
  active      boolean not null default true,
  created_at  timestamptz not null default now(),
  created_by  uuid,
  updated_at  timestamptz not null default now(),
  updated_by  uuid,
  version     bigint not null default 0,
  deleted_at  timestamptz
);

create table inventory.store (
  id           uuid primary key,
  facility_id  uuid not null references org.facility,
  code         text not null,
  name         text not null,
  type         text not null check (type in ('CENTRAL', 'PHARMACY', 'WARD')),
  created_at   timestamptz not null default now(),
  created_by   uuid,
  updated_at   timestamptz not null default now(),
  updated_by   uuid,
  version      bigint not null default 0,
  deleted_at   timestamptz,
  unique (facility_id, code)
);

create table inventory.batch (
  id              uuid primary key,
  item_id         uuid not null references inventory.item,
  batch_no        text not null,
  expiry_date     date not null,
  mrp             numeric(12,2) not null check (mrp >= 0),        -- per unit, GST inclusive (as printed)
  purchase_price  numeric(12,2) not null check (purchase_price >= 0),
  supplier_id     uuid references inventory.supplier,
  created_at      timestamptz not null default now(),
  unique (item_id, batch_no)
);
create index on inventory.batch (item_id, expiry_date);

-- Quantity on hand per store and batch. Never negative; rows are locked while issuing.
create table inventory.stock (
  store_id   uuid not null references inventory.store,
  batch_id   uuid not null references inventory.batch,
  item_id    uuid not null references inventory.item,
  quantity   int not null check (quantity >= 0),
  primary key (store_id, batch_id)
);
create index on inventory.stock (store_id, item_id);

-- Every movement, forever. balance_after is the item's total in that store after the movement.
create table inventory.stock_ledger (
  id              uuid primary key,
  store_id        uuid not null references inventory.store,
  item_id         uuid not null references inventory.item,
  batch_id        uuid not null references inventory.batch,
  movement        text not null check (movement in ('OPENING', 'GRN_IN', 'TRANSFER_IN', 'TRANSFER_OUT', 'DISPENSE_OUT',
                                                    'RETURN_IN', 'WASTAGE_OUT')),
  quantity        int not null check (quantity <> 0),     -- positive in, negative out
  balance_after   int not null check (balance_after >= 0),
  reference_type  text,
  reference_id    uuid,
  patient_id      uuid,
  reason          text,
  actor_id        uuid,
  actor_name      text not null,
  witness_id      uuid,
  witness_name    text,
  occurred_at     timestamptz not null default now()
);
create index on inventory.stock_ledger (store_id, item_id, occurred_at);
create index on inventory.stock_ledger (reference_type, reference_id);
create trigger stock_ledger_append_only before update or delete on inventory.stock_ledger
  for each row execute function core.forbid_change();

create table inventory.purchase_order (
  id           uuid primary key,
  po_number    text unique,                         -- assigned when ordered
  supplier_id  uuid not null references inventory.supplier,
  store_id     uuid not null references inventory.store,
  status       text not null check (status in ('DRAFT', 'ORDERED', 'PARTIALLY_RECEIVED', 'RECEIVED', 'CANCELLED')),
  ordered_at   timestamptz,
  created_at   timestamptz not null default now(),
  created_by   uuid,
  updated_at   timestamptz not null default now(),
  updated_by   uuid,
  version      bigint not null default 0,
  deleted_at   timestamptz
);

create table inventory.purchase_order_line (
  purchase_order_id  uuid not null references inventory.purchase_order on delete cascade,
  line_no            int not null,
  item_id            uuid not null references inventory.item,
  quantity           int not null check (quantity > 0),
  unit_price         numeric(12,2) not null check (unit_price >= 0),
  received           int not null default 0 check (received >= 0),
  primary key (purchase_order_id, line_no)
);

create table inventory.grn (
  id                uuid primary key,
  grn_number        text not null unique,
  purchase_order_id uuid references inventory.purchase_order,
  supplier_id       uuid not null references inventory.supplier,
  store_id          uuid not null references inventory.store,
  invoice_number    text not null,
  received_at       timestamptz not null default now(),
  received_by_name  text not null,
  created_by        uuid
);

create table inventory.grn_line (
  grn_id          uuid not null references inventory.grn,
  line_no         int not null,
  item_id         uuid not null references inventory.item,
  batch_id        uuid not null references inventory.batch,
  quantity        int not null check (quantity > 0),
  purchase_price  numeric(12,2) not null,
  primary key (grn_id, line_no)
);
