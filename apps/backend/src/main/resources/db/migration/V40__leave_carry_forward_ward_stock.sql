-- Unused leave of the previous year may be carried into the next, up to this many days. Null: nothing is carried.
alter table hr.leave_type add column carry_forward_days numeric(5,1) check (carry_forward_days > 0);

-- A controlled drug given on the ward leaves the ward store's stock.
alter table inventory.stock_ledger drop constraint stock_ledger_movement_check;
alter table inventory.stock_ledger add constraint stock_ledger_movement_check
  check (movement in ('OPENING', 'GRN_IN', 'TRANSFER_IN', 'TRANSFER_OUT', 'DISPENSE_OUT', 'RETURN_IN', 'WASTAGE_OUT',
                      'SUPPLIER_RETURN_OUT', 'WARD_ADMIN_OUT'));
