create schema if not exists pay;

create table pay.component (
  id      uuid primary key,
  name    text not null,
  kind    text not null check (kind in ('EARNING', 'DEDUCTION')),
  calc    text not null check (calc in ('FIXED', 'PERCENT')),   -- PERCENT is of basic pay
  active  boolean not null default true
);
create unique index component_name_uq on pay.component (lower(name));

-- A change adds a new structure from a month; earlier ones stay.
create table pay.salary_structure (
  id               uuid primary key,
  staff_id         uuid not null references hr.staff,
  effective_from   date not null,
  basic            numeric(12,2) not null check (basic > 0),
  created_by_name  text not null,
  created_at       timestamptz not null default now(),
  unique (staff_id, effective_from)
);

create table pay.salary_line (
  structure_id  uuid not null references pay.salary_structure on delete cascade,
  component_id  uuid not null references pay.component,
  value         numeric(12,2) not null check (value > 0),
  primary key (structure_id, component_id)
);

create table pay.run (
  id                 uuid primary key,
  facility_id        uuid not null references org.facility,
  month              date not null,
  status             text not null default 'DRAFT' check (status in ('DRAFT', 'FINALISED')),
  method             text not null,
  created_by_name    text not null,
  calculated_at      timestamptz not null default now(),
  finalised_by_name  text,
  finalised_at       timestamptz,
  unique (facility_id, month)
);

-- Names and amounts are copied, so a payslip reads the same whatever changes later.
create table pay.payslip (
  id               uuid primary key,
  run_id           uuid not null references pay.run on delete cascade,
  staff_id         uuid not null references hr.staff,
  employee_code    text not null,
  full_name        text not null,
  employed_days    int not null,
  unpaid_days      numeric(5,1) not null,
  unpaid_override  numeric(5,1),                 -- typed by HR under monthly totals
  earnings         numeric(12,2) not null,
  deductions       numeric(12,2) not null,
  net              numeric(12,2) not null,
  number           text unique,
  unique (run_id, staff_id)
);
create index on pay.payslip (staff_id);

create table pay.payslip_line (
  id          uuid primary key,
  payslip_id  uuid not null references pay.payslip on delete cascade,
  name        text not null,
  kind        text not null check (kind in ('EARNING', 'DEDUCTION')),
  amount      numeric(12,2) not null,
  adjustment  boolean not null default false,
  reason      text,
  position    int not null
);
create index on pay.payslip_line (payslip_id);

-- A finalised run is closed to everything, including direct SQL from the application's connection.
create function pay.refuse_finalised() returns trigger language plpgsql as $$
declare
  row record;
  state text;
begin
  if tg_op = 'DELETE' then row := old; else row := new; end if;
  if tg_table_name = 'run' then
    state := old.status;
  elsif tg_table_name = 'payslip' then
    select status into state from pay.run where id = row.run_id;
  else
    select r.status into state from pay.payslip p join pay.run r on r.id = p.run_id where p.id = row.payslip_id;
  end if;
  if state = 'FINALISED' then
    raise exception 'a finalised pay run cannot change';
  end if;
  return row;
end $$;

create trigger run_closed before update or delete on pay.run for each row execute function pay.refuse_finalised();
create trigger payslip_closed before insert or update or delete on pay.payslip for each row execute function pay.refuse_finalised();
create trigger line_closed before insert or update or delete on pay.payslip_line for each row execute function pay.refuse_finalised();

insert into access.role (id, code, name) values (gen_random_uuid(), 'PAYROLL_OFFICER', 'Payroll officer');

insert into access.permission (code, description) values
  ('payroll.manage',   'Set salaries and prepare pay runs'),
  ('payroll.finalise', 'Finalise and lock a pay run');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'payroll.manage'), ('SUPER_ADMIN', 'payroll.finalise'),
  ('HR_MANAGER', 'payroll.manage'), ('HR_MANAGER', 'payroll.finalise'),
  ('PAYROLL_OFFICER', 'payroll.manage'), ('PAYROLL_OFFICER', 'org.read'), ('PAYROLL_OFFICER', 'staff.read')
) as g(role_code, permission_code) on g.role_code = r.code
on conflict do nothing;
