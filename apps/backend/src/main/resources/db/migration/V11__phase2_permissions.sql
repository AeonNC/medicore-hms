insert into access.permission (code, description) values
  ('encounter.read',     'View OPD visits, vitals, notes, diagnoses and prescriptions'),
  ('vitals.write',       'Record triage and vital signs'),
  ('note.write',         'Write and sign clinical notes, set follow-up and finish visits'),
  ('diagnosis.write',    'Record and correct diagnoses'),
  ('prescription.write', 'Issue and cancel prescriptions'),
  ('referral.write',     'Refer patients to other departments'),
  ('billing.read',       'View bills and receipts'),
  ('billing.create',     'Create, edit and finalise bills'),
  ('billing.discount',   'Give discounts on bill lines'),
  ('billing.cancel',     'Cancel finalised bills without payments'),
  ('payment.collect',    'Collect payments and issue receipts'),
  ('tariff.manage',      'Maintain the price list'),
  ('dashboard.opd',      'View OPD and collection dashboards');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'encounter.read'), ('SUPER_ADMIN', 'vitals.write'), ('SUPER_ADMIN', 'note.write'),
  ('SUPER_ADMIN', 'diagnosis.write'), ('SUPER_ADMIN', 'prescription.write'), ('SUPER_ADMIN', 'referral.write'),
  ('SUPER_ADMIN', 'billing.read'), ('SUPER_ADMIN', 'billing.create'), ('SUPER_ADMIN', 'billing.discount'),
  ('SUPER_ADMIN', 'billing.cancel'), ('SUPER_ADMIN', 'payment.collect'), ('SUPER_ADMIN', 'tariff.manage'),
  ('SUPER_ADMIN', 'dashboard.opd'),
  ('HOSPITAL_ADMIN', 'tariff.manage'), ('HOSPITAL_ADMIN', 'billing.read'), ('HOSPITAL_ADMIN', 'dashboard.opd'),
  ('DOCTOR', 'encounter.read'), ('DOCTOR', 'vitals.write'), ('DOCTOR', 'note.write'), ('DOCTOR', 'diagnosis.write'),
  ('DOCTOR', 'prescription.write'), ('DOCTOR', 'referral.write'), ('DOCTOR', 'dashboard.opd'),
  ('NURSE', 'encounter.read'), ('NURSE', 'vitals.write'),
  ('PHARMACIST', 'encounter.read'),                   -- reads prescriptions; cannot touch diagnoses
  ('RECEPTIONIST', 'billing.read'), ('RECEPTIONIST', 'billing.create'), ('RECEPTIONIST', 'payment.collect'),
  ('RECEPTIONIST', 'dashboard.opd'),
  ('CASHIER', 'billing.read'), ('CASHIER', 'billing.create'), ('CASHIER', 'payment.collect'),
  ('BILLING_SUPERVISOR', 'billing.read'), ('BILLING_SUPERVISOR', 'billing.create'), ('BILLING_SUPERVISOR', 'billing.discount'),
  ('BILLING_SUPERVISOR', 'billing.cancel'), ('BILLING_SUPERVISOR', 'payment.collect'), ('BILLING_SUPERVISOR', 'tariff.manage'),
  ('BILLING_SUPERVISOR', 'dashboard.opd')
) as g(role_code, permission_code) on g.role_code = r.code;
