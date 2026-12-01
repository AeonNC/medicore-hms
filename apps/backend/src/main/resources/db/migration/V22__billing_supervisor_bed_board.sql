-- Billing supervisors set what a night costs, so they need to see the wards.
insert into access.role_permission (role_id, permission_code)
select id, 'bed.read' from access.role where code = 'BILLING_SUPERVISOR'
on conflict do nothing;
