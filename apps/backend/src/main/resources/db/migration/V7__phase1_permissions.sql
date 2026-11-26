insert into access.permission (code, description) values
  ('patient.read',            'View patient demographics, allergies and appointments'),
  ('patient.create',          'Register patients'),
  ('patient.update',          'Correct patient demographics, contacts, identifiers and insurance'),
  ('patient.read.restricted', 'Open restricted (sensitive) patient records without break-glass'),
  ('allergy.write',           'Record and inactivate allergies'),
  ('consent.manage',          'Capture and withdraw patient consent'),
  ('document.read',           'Download patient documents'),
  ('document.write',          'Upload patient documents'),
  ('staff.read',              'View staff and doctor profiles'),
  ('staff.manage',            'Create and change staff profiles'),
  ('bed.read',                'View wards and bed status'),
  ('bed.manage',              'Create wards and beds'),
  ('bed.status',              'Change bed housekeeping status'),
  ('availability.manage',     'Set doctor OPD timetables'),
  ('appointment.read',        'View appointments and slots'),
  ('appointment.manage',      'Book, check in, cancel appointments and issue walk-in tokens'),
  ('queue.read',              'View OPD queues'),
  ('queue.manage',            'Call, serve and skip queue tokens');

insert into access.role_permission (role_id, permission_code)
select r.id, p.code
from access.role r
join (values
  ('SUPER_ADMIN',        'patient.read'), ('SUPER_ADMIN', 'patient.create'), ('SUPER_ADMIN', 'patient.update'),
  ('SUPER_ADMIN',        'patient.read.restricted'), ('SUPER_ADMIN', 'allergy.write'), ('SUPER_ADMIN', 'consent.manage'),
  ('SUPER_ADMIN',        'document.read'), ('SUPER_ADMIN', 'document.write'), ('SUPER_ADMIN', 'staff.read'),
  ('SUPER_ADMIN',        'staff.manage'), ('SUPER_ADMIN', 'bed.read'), ('SUPER_ADMIN', 'bed.manage'), ('SUPER_ADMIN', 'bed.status'),
  ('SUPER_ADMIN',        'availability.manage'), ('SUPER_ADMIN', 'appointment.read'), ('SUPER_ADMIN', 'appointment.manage'),
  ('SUPER_ADMIN',        'queue.read'), ('SUPER_ADMIN', 'queue.manage'),
  -- Administrators run the hospital structure but do not browse patient records.
  ('HOSPITAL_ADMIN',     'staff.read'), ('HOSPITAL_ADMIN', 'staff.manage'), ('HOSPITAL_ADMIN', 'bed.read'),
  ('HOSPITAL_ADMIN',     'bed.manage'), ('HOSPITAL_ADMIN', 'availability.manage'), ('HOSPITAL_ADMIN', 'appointment.read'),
  ('HR_MANAGER',         'staff.read'), ('HR_MANAGER', 'staff.manage'),
  ('AUDITOR',            'staff.read'),
  ('RECEPTIONIST',       'patient.read'), ('RECEPTIONIST', 'patient.create'), ('RECEPTIONIST', 'patient.update'),
  ('RECEPTIONIST',       'consent.manage'), ('RECEPTIONIST', 'document.read'), ('RECEPTIONIST', 'document.write'),
  ('RECEPTIONIST',       'staff.read'), ('RECEPTIONIST', 'bed.read'), ('RECEPTIONIST', 'appointment.read'),
  ('RECEPTIONIST',       'appointment.manage'), ('RECEPTIONIST', 'queue.read'), ('RECEPTIONIST', 'queue.manage'),
  ('DOCTOR',             'patient.read'), ('DOCTOR', 'allergy.write'), ('DOCTOR', 'document.read'), ('DOCTOR', 'staff.read'),
  ('DOCTOR',             'bed.read'), ('DOCTOR', 'appointment.read'), ('DOCTOR', 'queue.read'), ('DOCTOR', 'queue.manage'),
  ('NURSE',              'patient.read'), ('NURSE', 'allergy.write'), ('NURSE', 'document.read'), ('NURSE', 'staff.read'),
  ('NURSE',              'bed.read'), ('NURSE', 'bed.status'), ('NURSE', 'appointment.read'), ('NURSE', 'queue.read'),
  ('NURSE',              'queue.manage'),
  ('LAB_TECH',           'patient.read'), ('PATHOLOGIST', 'patient.read'), ('RADIOLOGY_TECH', 'patient.read'),
  ('RADIOLOGIST',        'patient.read'), ('PHARMACIST', 'patient.read'),
  ('CASHIER',            'patient.read'), ('CASHIER', 'appointment.read'),
  ('BILLING_SUPERVISOR', 'patient.read'), ('BILLING_SUPERVISOR', 'appointment.read')
) as g(role_code, permission_code) on g.role_code = r.code
join access.permission p on p.code = g.permission_code;
