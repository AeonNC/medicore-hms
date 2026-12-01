-- Searching by the start of a name no longer needs to score every similar name: an ordinary index finds it at once.
create index patient_search_name_prefix on patient.patient (search_name text_pattern_ops) where deleted_at is null;
