-- A temporary password must be replaced before the account can do anything; TOTP two-factor sign-in.
alter table iam.user_account
  add column must_change_password boolean not null default false,
  add column totp_secret_enc      text,            -- AES-256-GCM (FieldCrypto); set but not enabled while enrolling
  add column totp_enabled         boolean not null default false,
  add column totp_last_step       bigint;          -- a code is accepted only for a later time step than this

-- Single-use codes for a lost authenticator, stored as SHA-256 hashes.
create table iam.recovery_code (
  user_id   uuid not null references iam.user_account,
  code_hash text not null,
  used_at   timestamptz,
  primary key (user_id, code_hash)
);
