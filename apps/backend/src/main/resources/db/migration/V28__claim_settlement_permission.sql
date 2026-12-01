-- Settling a claim marks bills as paid, so it is kept from those who only raise and update claims.
insert into access.permission (code, description) values ('insurance.settle', 'Record an insurer''s payment against bills');
insert into access.role_permission (role_id, permission_code)
select id, 'insurance.settle' from access.role where code in ('SUPER_ADMIN', 'BILLING_SUPERVISOR');
