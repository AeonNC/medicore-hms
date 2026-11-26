-- Append-only audit trail. Rows are written in the same transaction as the change they record.
-- A background sealer links committed rows into a SHA-256 hash chain (chain_pos order), so any
-- later edit is detectable by audit.verify(). Sealing is asynchronous to avoid serialising every
-- business transaction on a single lock.
create table audit.audit_log (
  seq           bigint generated always as identity primary key,
  occurred_at   timestamptz not null default now(),
  actor_id      uuid,
  action        text not null,
  resource_type text not null,
  resource_id   uuid,
  patient_id    uuid,
  outcome       text not null default 'SUCCESS' check (outcome in ('SUCCESS', 'FAILURE', 'DENIED')),
  reason        text,
  request_id    text,
  client_ip     text,
  detail        jsonb,
  chain_pos     bigint unique,
  prev_hash     bytea,
  hash          bytea
);
create index on audit.audit_log (actor_id, occurred_at);
create index on audit.audit_log (resource_type, resource_id);
create index on audit.audit_log (patient_id, occurred_at) where patient_id is not null;
create index audit_log_unsealed on audit.audit_log (seq) where hash is null;

create function audit.row_hash(r audit.audit_log, prev bytea) returns bytea
language sql stable as $$
  select sha256(convert_to(concat_ws('|', encode(prev, 'hex'), r.seq, extract(epoch from r.occurred_at),
    r.actor_id, r.action, r.resource_type, r.resource_id, r.patient_id, r.outcome, r.reason,
    r.request_id, r.client_ip, r.detail), 'UTF8'))
$$;

-- Only allowed change: sealing an unsealed row without touching its content.
create function audit.guard() returns trigger
language plpgsql as $$
begin
  if tg_op = 'UPDATE' then
    if old.hash is null and new.hash is not null
       and (old.seq, old.occurred_at, old.actor_id, old.action, old.resource_type, old.resource_id, old.patient_id,
            old.outcome, old.reason, old.request_id, old.client_ip, old.detail)
           is not distinct from
           (new.seq, new.occurred_at, new.actor_id, new.action, new.resource_type, new.resource_id, new.patient_id,
            new.outcome, new.reason, new.request_id, new.client_ip, new.detail) then
      return new;
    end if;
  end if;
  raise exception 'audit.audit_log is append-only' using errcode = 'insufficient_privilege';
end $$;

create trigger audit_log_guard before update or delete on audit.audit_log
  for each row execute function audit.guard();
create trigger audit_log_no_truncate before truncate on audit.audit_log
  for each statement execute function audit.guard();

create function audit.seal(max_rows int default 1000) returns int
language plpgsql as $$
declare
  r audit.audit_log;
  last_pos bigint;
  last_hash bytea;
  h bytea;
  n int := 0;
begin
  perform pg_advisory_xact_lock(hashtext('audit.seal'));
  select chain_pos, hash into last_pos, last_hash
    from audit.audit_log where chain_pos is not null order by chain_pos desc limit 1;
  for r in select * from audit.audit_log where hash is null order by seq limit max_rows loop
    h := audit.row_hash(r, last_hash);
    last_pos := coalesce(last_pos, 0) + 1;
    update audit.audit_log set chain_pos = last_pos, prev_hash = last_hash, hash = h where seq = r.seq;
    last_hash := h;
    n := n + 1;
  end loop;
  return n;
end $$;

create function audit.verify() returns table (ok boolean, checked bigint, first_bad bigint)
language plpgsql stable as $$
declare
  r audit.audit_log;
  prev bytea;
  n bigint := 0;
begin
  for r in select * from audit.audit_log where chain_pos is not null order by chain_pos loop
    n := n + 1;
    if r.chain_pos <> n or r.prev_hash is distinct from prev or r.hash <> audit.row_hash(r, prev) then
      return query select false, n, r.seq;
      return;
    end if;
    prev := r.hash;
  end loop;
  return query select true, n, null::bigint;
end $$;
