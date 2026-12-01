-- Sealing and checking the audit chain run with the owner's rights, so the application's own account (tools/db-roles.sql)
-- needs no right to change audit rows. The search path is fixed so nothing can be substituted for what they call.
alter function audit.seal(int) security definer set search_path = audit, pg_catalog;
alter function audit.verify() security definer set search_path = audit, pg_catalog;

-- Writing the audit anchor file is done by a role of its own, so an auditor who may only read cannot trigger it.
insert into access.permission (code, description) values ('audit.anchor', 'Write the audit anchor now');
insert into access.role_permission (role_id, permission_code) select id, 'audit.anchor' from access.role where code = 'SUPER_ADMIN';
