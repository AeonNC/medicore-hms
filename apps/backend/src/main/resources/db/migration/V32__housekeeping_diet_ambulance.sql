create schema if not exists housekeeping;
create schema if not exists diet;
create schema if not exists ambulance;

create table housekeeping.task (
  id             uuid primary key default gen_random_uuid(),
  bed_id         uuid not null references org.bed,
  facility_id    uuid not null references org.facility,
  status         text not null default 'OPEN' check (status in ('OPEN', 'ASSIGNED', 'DONE', 'CLOSED')),
  assigned_to    uuid references hr.staff,
  assigned_name  text,
  raised_at      timestamptz not null default now(),
  done_at        timestamptz,
  done_by_name   text
);
create unique index task_one_open on housekeeping.task (bed_id) where status in ('OPEN', 'ASSIGNED');
create index on housekeeping.task (facility_id, status);

-- Every way a bed goes to cleaning raises a task; leaving cleaning by another route closes it.
create function housekeeping.follow_bed() returns trigger language plpgsql as $$
begin
  if new.status = 'CLEANING' and old.status <> 'CLEANING' then
    insert into housekeeping.task (bed_id, facility_id)
    select new.id, w.facility_id from org.ward w where w.id = new.ward_id
    on conflict do nothing;
  elsif old.status = 'CLEANING' and new.status <> 'CLEANING' then
    update housekeeping.task set status = 'CLOSED', done_at = now() where bed_id = new.id and status in ('OPEN', 'ASSIGNED');
  end if;
  return new;
end $$;
create trigger bed_cleaning after update of status on org.bed for each row execute function housekeeping.follow_bed();

insert into housekeeping.task (bed_id, facility_id)
select b.id, w.facility_id from org.bed b join org.ward w on w.id = b.ward_id where b.status = 'CLEANING' and b.deleted_at is null;

create table diet.diet_order (
  id               uuid primary key,
  admission_id     uuid not null references inpatient.admission,
  diet_type        text not null check (diet_type in
                     ('NORMAL', 'SOFT', 'LIQUID', 'DIABETIC', 'LOW_SALT', 'RENAL', 'NIL_BY_MOUTH', 'OTHER')),
  instructions     text,
  ordered_by_name  text not null,
  ordered_at       timestamptz not null default now(),
  ended_at         timestamptz
);
create unique index diet_one_current on diet.diet_order (admission_id) where ended_at is null;

-- Keyed by stay and day, so replacing the order during the day does not serve the same meal again.
create table diet.delivery (
  admission_id       uuid not null references inpatient.admission,
  day                date not null,
  meal               text not null check (meal in ('BREAKFAST', 'LUNCH', 'DINNER')),
  order_id           uuid not null references diet.diet_order,
  delivered_by_name  text not null,
  delivered_at       timestamptz not null default now(),
  primary key (admission_id, day, meal)
);

create table ambulance.vehicle (
  id            uuid primary key,
  facility_id   uuid not null references org.facility,
  registration  text not null unique,
  type          text not null check (type in ('BASIC', 'ADVANCED', 'TRANSPORT')),
  active        boolean not null default true
);

create table ambulance.trip (
  id                 uuid primary key,
  number             text not null unique,
  facility_id        uuid not null references org.facility,
  caller_name        text not null,
  caller_phone_enc   text not null,
  pickup_enc         text not null,
  destination        text not null,
  priority           text not null check (priority in ('EMERGENCY', 'ROUTINE')),
  note               text,
  status             text not null default 'REQUESTED'
                       check (status in ('REQUESTED', 'ASSIGNED', 'EN_ROUTE', 'ARRIVED', 'COMPLETED', 'CANCELLED')),
  vehicle_id         uuid references ambulance.vehicle,
  driver_name        text,
  requested_at       timestamptz not null default now(),
  requested_by_name  text not null,
  assigned_at        timestamptz,
  en_route_at        timestamptz,
  arrived_at         timestamptz,
  closed_at          timestamptz,
  cancel_reason      text
);
create unique index trip_one_active_per_vehicle on ambulance.trip (vehicle_id) where status in ('ASSIGNED', 'EN_ROUTE', 'ARRIVED');
create index on ambulance.trip (facility_id, requested_at);

insert into access.role (code, name) values
  ('HOUSEKEEPING_SUPERVISOR', 'Housekeeping supervisor'), ('DIETITIAN', 'Dietitian'),
  ('AMBULANCE_COORDINATOR', 'Ambulance coordinator');

insert into access.permission (code, description) values
  ('hk.manage',   'Assign and finish cleaning tasks'),
  ('diet.order',  'Order a diet for an inpatient'),
  ('diet.serve',  'View ward meal lists and record meals delivered'),
  ('amb.manage',  'Manage ambulances and trips');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'hk.manage'), ('SUPER_ADMIN', 'diet.order'), ('SUPER_ADMIN', 'diet.serve'), ('SUPER_ADMIN', 'amb.manage'),
  ('HOSPITAL_ADMIN', 'hk.manage'), ('HOSPITAL_ADMIN', 'amb.manage'),
  ('NURSE', 'hk.manage'), ('NURSE', 'diet.serve'), ('DOCTOR', 'diet.order'), ('DOCTOR', 'diet.serve'), ('RECEPTIONIST', 'amb.manage'),
  ('HOUSEKEEPING_SUPERVISOR', 'hk.manage'), ('HOUSEKEEPING_SUPERVISOR', 'org.read'), ('HOUSEKEEPING_SUPERVISOR', 'staff.read'),
  ('DIETITIAN', 'diet.order'), ('DIETITIAN', 'diet.serve'), ('DIETITIAN', 'org.read'),
  ('AMBULANCE_COORDINATOR', 'amb.manage'), ('AMBULANCE_COORDINATOR', 'org.read')
) as g(role_code, permission_code) on g.role_code = r.code
on conflict do nothing;
