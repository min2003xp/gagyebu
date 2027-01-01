-- 005: 결제 알림 자동 입력 (확인 대기함 + 폰마다 따로 쓰는 연결 키)
-- Supabase > SQL Editor 에 붙여넣고 Run. 여러 번 실행해도 안전.
--
-- 보안 원칙
--  1. 연결 키로는 '대기함에 넣기'만 된다. 가계부를 읽거나 고칠 수 없다.
--  2. 키 원본은 저장하지 않는다. 되돌릴 수 없는 지문(SHA-256)만 저장한다.
--  3. 앱에서는 대기함을 보기만 하고, 처리(확정·무시)는 아래 함수로만 한다.
--  4. 처리한 알림의 원문은 바로 지우고, 기록도 30일 뒤에 지운다.

-- 연결된 폰 -----------------------------------------------------------
create table if not exists ingest_devices (
  id           uuid primary key default gen_random_uuid(),
  household_id uuid not null references households on delete cascade,
  who          text not null check (who in ('a', 'b')),
  label        text not null default '',
  token_hash   text unique not null,
  created_at   timestamptz not null default now(),
  last_used_at timestamptz,
  window_start timestamptz not null default now(),  -- 한 시간에 몇 번 보냈는지 세는 용도
  window_count int not null default 0
);

-- 확인 대기함 ----------------------------------------------------------
create table if not exists inbox (
  id           uuid primary key default gen_random_uuid(),
  household_id uuid not null references households on delete cascade,
  device_id    uuid references ingest_devices on delete set null,
  who          text not null check (who in ('a', 'b')),
  kind         text not null check (kind in ('expense', 'charge', 'cancel')),
  amount       bigint check (amount > 0),          -- 못 읽었으면 비워 둔다
  merchant     text not null default '',
  issuer       text not null default '',
  date         date not null,
  raw          text not null default '',           -- 카드번호·이름·잔액을 가린 원문
  raw_hash     text not null,
  maybe_dup    boolean not null default false,
  status       text not null default 'pending' check (status in ('pending', 'done', 'dismissed')),
  created_at   timestamptz not null default now(),
  handled_at   timestamptz
);
create index if not exists inbox_pending_idx on inbox (household_id, created_at);

alter table ingest_devices enable row level security;
alter table inbox          enable row level security;

-- 폰 목록(지문 포함)은 앱에서 직접 못 읽는다. 대기함은 우리 가구 것만 '보기'만 된다.
revoke all on ingest_devices from anon, authenticated;
revoke all on inbox          from anon, authenticated;
grant select on inbox to authenticated;
drop policy if exists "우리 가구만 보기" on inbox;
create policy "우리 가구만 보기" on inbox for select to authenticated using (household_id = my_household());

-- 폰 연결: 새 키를 만들고 원본은 이때 딱 한 번만 돌려준다 -----------------
create or replace function create_ingest_device(p_label text) returns text
language plpgsql security definer set search_path = public as $$
declare hid uuid; w text; token text;
begin
  select household_id, who into hid, w from members where user_id = auth.uid();
  if hid is null then raise exception '로그인이 필요해요'; end if;
  if (select count(*) from ingest_devices where household_id = hid) >= 6 then
    raise exception '연결된 폰이 너무 많아요. 안 쓰는 연결을 먼저 끊어 주세요';
  end if;
  token := 'gb_' || replace(gen_random_uuid()::text || gen_random_uuid()::text, '-', '');
  insert into ingest_devices (household_id, who, label, token_hash)
  values (hid, w, left(coalesce(trim(p_label), ''), 20), encode(sha256(convert_to(token, 'UTF8')), 'hex'));
  return token;
end $$;

create or replace function list_ingest_devices()
returns table (id uuid, who text, label text, created_at timestamptz, last_used_at timestamptz)
language sql stable security definer set search_path = public as $$
  select d.id, d.who, d.label, d.created_at, d.last_used_at
  from ingest_devices d where d.household_id = my_household() order by d.created_at
$$;

-- 연결 끊기: 폰을 잃어버렸을 때 상대방도 끊을 수 있게 가구 단위로 허용
create or replace function revoke_ingest_device(p_id uuid) returns void
language sql security definer set search_path = public as $$
  delete from ingest_devices where id = p_id and household_id = my_household()
$$;

-- 서버 함수(ingest)만 부를 수 있다 ---------------------------------------
-- p_kind 가 비어 있으면 키만 확인하고 아무것도 저장하지 않는다.
create or replace function ingest_add(
  p_token_hash text, p_kind text, p_amount bigint, p_merchant text, p_issuer text, p_date date, p_raw text
) returns text
language plpgsql security definer set search_path = public as $$
declare dev ingest_devices; h text; dup boolean;
begin
  -- for update: 같은 폰의 요청은 한 줄로 세워서 중복 검사가 새지 않게 한다
  select * into dev from ingest_devices where token_hash = p_token_hash for update;
  if not found then return 'unauthorized'; end if;

  if dev.window_start < now() - interval '1 hour' then
    update ingest_devices set window_start = now(), window_count = 1, last_used_at = now() where id = dev.id;
  elsif dev.window_count >= 200 then
    return 'limited';
  else
    update ingest_devices set window_count = window_count + 1, last_used_at = now() where id = dev.id;
  end if;

  delete from inbox where household_id = dev.household_id and status <> 'pending' and handled_at < now() - interval '30 days';

  if p_kind is null then return 'ignored'; end if;

  -- 폰이 같은 알림을 연달아 두 번 보내는 경우
  h := encode(sha256(convert_to(p_raw, 'UTF8')), 'hex');
  if exists (select 1 from inbox where device_id = dev.id and raw_hash = h and created_at > now() - interval '2 minutes') then
    return 'duplicate';
  end if;
  -- 문자와 앱 알림이 둘 다 온 것일 수도, 진짜 두 번 산 것일 수도 있다: 버리지 않고 표시만 한다
  dup := p_amount is not null and exists (
    select 1 from inbox where household_id = dev.household_id and kind = p_kind and amount = p_amount
      and created_at > now() - interval '10 minutes');

  insert into inbox (household_id, device_id, who, kind, amount, merchant, issuer, date, raw, raw_hash, maybe_dup)
  values (dev.household_id, dev.id, dev.who, p_kind, p_amount, left(coalesce(p_merchant, ''), 40),
          left(coalesce(p_issuer, ''), 20), p_date, left(p_raw, 1000), h, dup);
  return 'saved';
end $$;

-- 확정: '대기함에서 빼기'와 '내역에 넣기'를 한 번에. 두 폰이 동시에 눌러도 한 번만 들어간다.
create or replace function confirm_inbox(p_id uuid, p_tx jsonb) returns setof transactions
language plpgsql security definer set search_path = public as $$
declare hid uuid := my_household();
begin
  update inbox set status = 'done', raw = '', handled_at = now()
  where id = p_id and household_id = hid and status = 'pending';
  if not found then raise exception '이미 처리한 내역이에요'; end if;

  return query insert into transactions
    (household_id, type, amount, date, category_id, who, memo, payment_id, excluded, paid_amount)
  values (hid, p_tx->>'type', (p_tx->>'amount')::bigint, (p_tx->>'date')::date, (p_tx->>'category_id')::uuid,
          p_tx->>'who', left(coalesce(p_tx->>'memo', ''), 40), (p_tx->>'payment_id')::uuid,
          coalesce((p_tx->>'excluded')::boolean, false), (p_tx->>'paid_amount')::bigint)
  returning *;
end $$;

create or replace function dismiss_inbox(p_id uuid) returns void
language sql security definer set search_path = public as $$
  update inbox set status = 'dismissed', raw = '', handled_at = now()
  where id = p_id and household_id = my_household() and status = 'pending'
$$;

-- 누가 어떤 함수를 부를 수 있나 -------------------------------------------
revoke all on function ingest_add(text, text, bigint, text, text, date, text) from public, anon, authenticated;
grant execute on function ingest_add(text, text, bigint, text, text, date, text) to service_role;

revoke all on function create_ingest_device(text)   from public, anon;
revoke all on function list_ingest_devices()        from public, anon;
revoke all on function revoke_ingest_device(uuid)   from public, anon;
revoke all on function confirm_inbox(uuid, jsonb)   from public, anon;
revoke all on function dismiss_inbox(uuid)          from public, anon;
grant execute on function create_ingest_device(text)   to authenticated;
grant execute on function list_ingest_devices()        to authenticated;
grant execute on function revoke_ingest_device(uuid)   to authenticated;
grant execute on function confirm_inbox(uuid, jsonb)   to authenticated;
grant execute on function dismiss_inbox(uuid)          to authenticated;

-- 실시간 동기화 ----------------------------------------------------------
do $$
begin
  if not exists (select 1 from pg_publication_tables where pubname = 'supabase_realtime' and tablename = 'inbox') then
    alter publication supabase_realtime add table inbox;
  end if;
end $$;
