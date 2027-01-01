-- 006: 가계부에 등록한 결제수단의 알림만 대기함에 넣는다
-- Supabase > SQL Editor 에 붙여넣고 Run. 여러 번 실행해도 안전.
--
-- 등록 안 된 카드(용돈 카드, 복지포인트 등)의 알림은 저장하지 않고 바로 버린다.
-- 결제수단을 새로 등록하거나 지우면 그때부터 바로 적용된다.

-- 알림의 카드사 이름 -> 등록한 이름에서 찾을 글자
create or replace function issuer_words(p_issuer text, p_raw text) returns text[]
language sql immutable set search_path = public as $$
  select case p_issuer
    when '국민' then array['국민', 'kb']
    when '농협' then array['농협', 'nh']
    when '비씨' then array['비씨', 'bc']
    when '기업' then array['기업', 'ibk']
    when '우리' then array['우리카드', '우리은행', '우리체크']
    when '성남' then array['성남', 'chak']
    when 'chak' then array['성남', 'chak', '지역']
    -- 간편결제(페이)와 은행 카드는 다른 결제수단이다
    when '카카오' then case when p_raw like '%카카오페이%' and p_raw not like '%카카오뱅크%' then array['카카오페이'] else array['카카오뱅크'] end
    when '토스' then case when p_raw ~ '토스페이(?!먼츠)' and p_raw not like '%토스뱅크%' then array['토스페이'] else array['토스'] end
    else array[lower(p_issuer)]
  end
$$;

-- 이 사람의 폰에서 온 알림이 등록된 결제수단 것인가
--  · 카드 알림은 카드끼리, 상품권 알림은 상품권끼리 비교
--  · 이름에 상대방 이름이 붙은 결제수단(예: 국민체크(아내))은 내 것이 아니므로 뺀다
create or replace function is_registered(p_household uuid, p_who text, p_issuer text, p_raw text) returns boolean
language sql stable set search_path = public as $$
  select exists (
    select 1 from payment_methods p join households h on h.id = p.household_id
    where p.household_id = p_household
      and (p.kind = 'prepaid') = (p_issuer in ('성남', '온누리', 'chak'))
      and exists (select 1 from unnest(issuer_words(p_issuer, p_raw)) w where w <> '' and position(w in lower(p.name)) > 0)
      and not (
        coalesce(h.names->>(case p_who when 'a' then 'b' else 'a' end), '') <> ''
        and position(h.names->>(case p_who when 'a' then 'b' else 'a' end) in p.name) > 0)
  )
$$;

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

  -- 등록 안 된 결제수단은 여기서 끝. 아무것도 저장하지 않는다
  if not is_registered(dev.household_id, dev.who, coalesce(p_issuer, ''), p_raw) then return 'unregistered'; end if;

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

revoke all on function issuer_words(text, text)             from public, anon, authenticated;
revoke all on function is_registered(uuid, text, text, text) from public, anon, authenticated;
revoke all on function ingest_add(text, text, bigint, text, text, date, text) from public, anon, authenticated;
grant execute on function ingest_add(text, text, bigint, text, text, date, text) to service_role;
