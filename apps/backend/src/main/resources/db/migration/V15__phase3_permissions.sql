insert into access.permission (code, description) values
  ('inventory.read',      'View items, stock, ledgers, purchase orders and alerts'),
  ('item.manage',         'Maintain the item master, suppliers and stores'),
  ('purchase.manage',     'Raise, order and cancel purchase orders'),
  ('grn.receive',         'Receive goods (GRN) into stock'),
  ('stock.transfer',      'Transfer stock between stores'),
  ('stock.wastage',       'Write off expired, damaged or lost stock'),
  ('pharmacy.dispense',   'Dispense against prescriptions'),
  ('pharmacy.return',     'Accept patient returns of dispensed items'),
  ('controlled.dispense', 'Dispense or write off NDPS / Schedule X drugs'),
  ('controlled.witness',  'Witness controlled-drug movements with own password'),
  ('controlled.read',     'View the controlled-drug register'),
  ('patient.breakglass',  'Emergency access to restricted records (clinical staff only; reviewed)');

insert into access.role_permission (role_id, permission_code)
select r.id, g.permission_code
from access.role r
join (values
  ('SUPER_ADMIN', 'inventory.read'), ('SUPER_ADMIN', 'item.manage'), ('SUPER_ADMIN', 'purchase.manage'),
  ('SUPER_ADMIN', 'grn.receive'), ('SUPER_ADMIN', 'stock.transfer'), ('SUPER_ADMIN', 'stock.wastage'),
  ('SUPER_ADMIN', 'pharmacy.dispense'), ('SUPER_ADMIN', 'pharmacy.return'), ('SUPER_ADMIN', 'controlled.dispense'),
  ('SUPER_ADMIN', 'controlled.witness'), ('SUPER_ADMIN', 'controlled.read'),
  ('HOSPITAL_ADMIN', 'inventory.read'),
  ('AUDITOR', 'inventory.read'), ('AUDITOR', 'controlled.read'),
  ('STORE_MANAGER', 'inventory.read'), ('STORE_MANAGER', 'item.manage'), ('STORE_MANAGER', 'purchase.manage'),
  ('STORE_MANAGER', 'grn.receive'), ('STORE_MANAGER', 'stock.transfer'), ('STORE_MANAGER', 'stock.wastage'),
  ('STORE_MANAGER', 'controlled.witness'), ('STORE_MANAGER', 'controlled.read'),
  ('PHARMACIST', 'inventory.read'), ('PHARMACIST', 'grn.receive'), ('PHARMACIST', 'stock.transfer'),
  ('PHARMACIST', 'stock.wastage'), ('PHARMACIST', 'pharmacy.dispense'), ('PHARMACIST', 'pharmacy.return'),
  ('PHARMACIST', 'controlled.dispense'), ('PHARMACIST', 'controlled.witness'), ('PHARMACIST', 'controlled.read'),
  ('PHARMACIST', 'patient.read'),
  ('NURSE', 'controlled.witness'),
  ('SUPER_ADMIN', 'patient.breakglass'), ('DOCTOR', 'patient.breakglass'), ('NURSE', 'patient.breakglass')
) as g(role_code, permission_code) on g.role_code = r.code
on conflict do nothing;
