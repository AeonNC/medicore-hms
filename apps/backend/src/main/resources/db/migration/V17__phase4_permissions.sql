insert into access.permission (code, description) values
  ('admission.read',   'View inpatients, their beds and stay history'),
  ('admission.manage', 'Admit patients and move them between beds'),
  ('mar.write',        'Record medicines given, held or refused'),
  ('discharge.write',  'Write the discharge summary and discharge patients');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'admission.read'), ('SUPER_ADMIN', 'admission.manage'), ('SUPER_ADMIN', 'mar.write'), ('SUPER_ADMIN', 'discharge.write'),
  ('DOCTOR', 'admission.read'), ('DOCTOR', 'admission.manage'), ('DOCTOR', 'discharge.write'),
  ('NURSE', 'admission.read'), ('NURSE', 'admission.manage'), ('NURSE', 'mar.write'),
  ('RECEPTIONIST', 'admission.read'), ('RECEPTIONIST', 'admission.manage')
) as g(role_code, permission_code) on g.role_code = r.code;
