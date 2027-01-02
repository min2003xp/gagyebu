// Supabase Edge Function: ingest
// 폰의 자동화 앱(MacroDroid, 단축어)이 보낸 결제 알림을 읽어 '확인 대기함'에 넣는다.
//
// 보내는 법: POST, 헤더 x-ingest-token: 앱 설정에서 받은 연결 키, 본문: 알림 글자 그대로
// 설정에서 'Verify JWT' 는 꺼 둔다. 대신 폰마다 다른 연결 키로 확인한다.
// (SUPABASE_URL, SUPABASE_SERVICE_ROLE_KEY 는 Supabase가 자동으로 넣어 준다)
//
// 보안: 알림 글자는 로그에 절대 남기지 않는다. 결제와 상관없는 글자는 저장하지 않고 버린다.
// 외부 라이브러리를 쓰지 않는다 (남의 코드가 결제 내용을 볼 일이 없게).

const MAX_BYTES = 8 * 1024;

export type Parsed = {
  kind: 'expense' | 'charge' | 'cancel'; amount: number | null; merchant: string; issuer: string; date: string; raw: string;
};

// [가계부에서 쓸 이름, 알림에 나오는 모양] — 글에서 가장 먼저 나온 것이 카드사다 (가게 이름은 뒤에 나온다)
const ISSUERS: [string, RegExp][] = [
  ['성남', /성남사랑/], ['온누리', /온누리/], ['chak', /chak|지역(사랑)?상품권/i],
  ['현대', /현대카드|\[현대\]/], ['신한', /신한/], ['삼성', /삼성(카드|\s*[\d*]{4})|\[삼성\]/],
  ['국민', /KB|국민(카드|은행)/], ['롯데', /롯데카드|\[롯데\]/], ['하나', /하나(카드|은행)|\[하나\]/],
  ['우리', /우리(카드|은행)|\[우리\]/], ['농협', /NH(?!N)|농협/], ['비씨', /BC카드|비씨/], ['기업', /IBK|기업은행/],
  ['카카오', /카카오(페이|뱅크)/], ['토스', /토스(?!페이먼츠)/], ['네이버', /네이버페이/],
];
const VOUCHER = new Set(['성남', '온누리', 'chak']);

function findIssuer(t: string) {
  const hits = ISSUERS.map(([n, re]) => ({ n, at: t.search(re) })).filter(h => h.at >= 0).sort((a, b) => a.at - b.at);
  // chak 앱은 여러 상품권을 담는다: 상품권 이름이 적혀 있으면 그걸 쓴다
  if (hits[0]?.n === 'chak') return hits.find(h => h.n === '성남' || h.n === '온누리')?.n ?? 'chak';
  return hits[0]?.n;
}

const SECRET = /인증\s*번호|인증\s*코드|비밀번호|보안\s*코드|OTP|본인\s*확인/i;
const NOT_PAYMENT = /\(광고\)|\[광고\]|결제\s*예정|출금\s*예정|결제일(?!시)|명세서|청구\s*금액|결제\s*대금|승인\s*거절|결제\s*실패|한도\s*초과/;
const PAYMENT = /승인|결제|취소|환불|충전|사용|일시불|할부/;

// 저장하기 전에 개인정보를 가린다
export function mask(s: string) {
  return s
    .replace(/(누적|잔액|잔여|한도)([^\d\n]{0,12})[\d,]+\s*원?/g, '$1 ***')
    .replace(/[\d*]{4}[-\s][\d*]{4}[-\s][\d*]{4}[-\s][\d*]{1,4}/g, '****')   // 카드번호
    .replace(/01\d[-\s]?\d{3,4}[-\s]?\d{4}/g, '****')                          // 전화번호
    .replace(/\d{2,6}-\d{2,6}-\d{2,8}(-\d{1,4})?/g, m => (/^20\d\d-\d\d-\d\d$/.test(m) ? m : '****')) // 계좌번호
    .replace(/(?<![\d,])\d{10,16}(?![\d,])/g, '****')
    .replace(/\((?=[\d*]{3,4}\))[\d*]+\)/g, '(****)')                          // 카드 끝자리
    .replace(/(카드|삼성|신한|현대|롯데|하나|우리|국민|농협|비씨|KB|NH|BC)\s*[\d*]{4}(?![\d,원/:.-])/g, '$1****')
    .replace(/(?<![가-힣])[가-힣][*○]{1,2}[가-힣]?(?!(?!님|고객)[가-힣A-Za-z])/g, '***')   // 홍*동
    .replace(/(?<![가-힣])[가-힣]{2,4}(?=\s?(고객)?님)/g, m => (m === '고객' ? m : '***'));
}

const won = (s: string) => Number(s.replace(/,/g, ''));

function findAmount(t: string, kind: string): number | null {
  const labels = kind === 'charge' ? /충전\s*(?:금액|액)?\s*[:：]?\s*([\d,]+)\s*원/
    : /(?:승인|결제|이용|사용|취소|환불)\s*금액\s*[:：]?\s*([\d,]+)\s*원/;
  const m = t.match(labels) ?? t.match(/([\d,]*\d)\s*원/);
  const n = m ? won(m[1]) : 0;
  return n > 0 && n < 1e10 ? n : null;
}

// 알림에는 보통 연도가 없다: 올해로 보고, 미래가 되면 작년으로 본다
function findDate(t: string, now: Date) {
  const kst = new Date(now.getTime() + 9 * 3600e3);
  const iso = (d: Date) => d.toISOString().slice(0, 10);
  const today = iso(kst);
  const full = t.match(/(20\d\d)\s*[-./년]\s*(\d{1,2})\s*[-./월]\s*(\d{1,2})/);
  const md = full ?? t.match(/(?<!\d)()(\d{1,2})\s*[/월]\s*(\d{1,2})(?!\d)/) ?? t.match(/(?<![\d.])()(\d{1,2})[.-](\d{1,2})(?=\s+\d{1,2}:\d\d)/);
  if (!md) return today;
  const [mo, da] = [Number(md[2]), Number(md[3])];
  const make = (y: number) => {
    const d = new Date(Date.UTC(y, mo - 1, da));
    return d.getUTCMonth() === mo - 1 && d.getUTCDate() === da ? iso(d) : null;
  };
  const tomorrow = iso(new Date(kst.getTime() + 86400e3));
  let d = make(md[1] ? Number(md[1]) : kst.getUTCFullYear());
  if (d && !md[1] && d > tomorrow) d = make(kst.getUTCFullYear() - 1);
  return d && d <= tomorrow ? d : today;
}

// 가게 이름에서 군더더기를 떼어 낸다
const clean = (s: string) => s
  .replace(/(누적|잔액|잔여|한도).*$/, '')
  .replace(/\*{3,}|\(\*+\)/g, ' ')
  .replace(/^[\s:：\-·,|/\])]+|[\s:：\-·,|/[(]+$/g, '')
  .replace(/\s+/g, ' ').trim();
const NOISE = /^(\[?web발신\]?|일시불|할부|\d+\s*개월|승인|취소|결제|완료|사용|체크|신용|국내|해외|정상|고객님?|님|원)*$/i;

function findMerchant(t: string, issuer: string) {
  const labeled = t.match(/(?:가맹점\s*명?|사용처|이용처|결제처|사용\s*장소|이용\s*가맹점)\s*[:：]?\s*([^\n]+)/);
  if (labeled && clean(labeled[1])) return clean(labeled[1]);

  // 대부분의 카드 문자는 '날짜 시각' 바로 뒤에 가게 이름이 온다
  const time = t.match(/\d{1,2}:\d\d(?::\d\d)?/);
  if (time) {
    for (const line of t.slice(time.index! + time[0].length).split('\n')) {
      const c = clean(line.replace(/[\d,]+\s*원.*$/, ''));
      if (c && !NOISE.test(c.replace(/\s/g, ''))) return c;
    }
  }
  // '○○에서 5,000원' 모양
  const at = t.match(/([^\n\]]+?)에서\s*[\d,]+\s*원/);
  if (at && clean(at[1])) return clean(at[1]);

  // 남은 줄 중에서 금액·날짜·카드 이름이 아닌 것
  const re = ISSUERS.find(([n]) => n === issuer)?.[1];
  const parts = t.split(/\n|\s*[·|]\s*/);
  // '○○ 5,000원 결제' 모양
  for (const line of parts) {
    const c = clean(line.match(/^(.+?)\s+[\d,]+\s*원\s*(?:결제|승인|사용)/)?.[1] ?? '');
    if (c.length > 1 && !/카드|은행|상품권|알림|안내|발신|금액/.test(c) && !PAYMENT.test(c) && !re?.test(c) && !NOISE.test(c.replace(/\s/g, ''))) return c;
  }
  for (const line of parts) {
    if (/[\d,]+\s*원|\d{1,2}[/:]\d{1,2}|카드|은행|상품권|알림|안내|발신/.test(line) || PAYMENT.test(line) || re?.test(line)) continue;
    const c = clean(line);
    if (c && !NOISE.test(c.replace(/\s/g, ''))) return c;
  }
  return '';
}

/** 결제 알림이 아니면 null (저장하지 않고 버린다) */
export function parse(text: string, now = new Date()): Parsed | null {
  const src = text.normalize('NFC').replace(/\r\n?/g, '\n').replace(/[\u0000-\u0009\u000b-\u001f\u200b-\u200f\u202a-\u202e\u2066-\u2069\ufeff]/g, ' ').trim();
  if (!src || SECRET.test(src) || NOT_PAYMENT.test(src) || !PAYMENT.test(src)) return null;
  if (!/\d\s*원|(USD|JPY|EUR|CNY|US\$)\s*[\d,.]+/.test(src)) return null;
  const issuer = findIssuer(src);
  if (!issuer) return null;   // 카드사·상품권 이름이 없으면 그냥 대화일 수 있다

  const raw = mask(src).slice(0, 1000);
  const kind = /취소|환불/.test(raw) ? 'cancel'
    : VOUCHER.has(issuer) && /충전(?!소)/.test(raw) && !/가맹점|사용처|결제처/.test(raw) ? 'charge' : 'expense';
  return {
    kind, issuer, raw, amount: findAmount(raw, kind), date: findDate(raw, now),
    merchant: kind === 'charge' ? '' : findMerchant(raw, issuer).slice(0, 40),
  };
}

const json = (data: unknown, status = 200) =>
  new Response(JSON.stringify(data), { status, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' } });

// 너무 큰 본문은 다 받기 전에 끊는다
async function readBody(req: Request): Promise<string | null> {
  if (Number(req.headers.get('content-length') ?? 0) > MAX_BYTES) return null;
  const reader = req.body?.getReader();
  if (!reader) return '';
  const chunks: Uint8Array[] = [];
  let size = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    size += value.length;
    if (size > MAX_BYTES) { await reader.cancel(); return null; }
    chunks.push(value);
  }
  const all = new Uint8Array(size);
  let at = 0;
  for (const c of chunks) { all.set(c, at); at += c.length; }
  return new TextDecoder().decode(all);
}

// 본문은 글자 그대로, 또는 {"text": "..."} 둘 다 받는다
function bodyText(body: string) {
  try {
    const j = JSON.parse(body);
    if (j && typeof j.text === 'string') return j.text as string;
  } catch { /* 그냥 글자 */ }
  return body;
}

Deno.serve(async req => {
  try {
    if (req.method !== 'POST') return json({ error: 'method' }, 405);
    const token = req.headers.get('x-ingest-token')?.trim() ?? '';
    if (!/^gb_[0-9a-f]{64}$/.test(token)) return json({ error: 'unauthorized' }, 401);
    const body = await readBody(req);
    if (body === null) return json({ error: 'too large' }, 413);

    const digest = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(token));
    const hash = [...new Uint8Array(digest)].map(b => b.toString(16).padStart(2, '0')).join('');
    const p = parse(bodyText(body));

    const key = Deno.env.get('SUPABASE_SERVICE_ROLE_KEY')!;
    const res = await fetch(`${Deno.env.get('SUPABASE_URL')}/rest/v1/rpc/ingest_add`, {
      method: 'POST',
      headers: { apikey: key, Authorization: `Bearer ${key}`, 'Content-Type': 'application/json' },
      body: JSON.stringify({
        p_token_hash: hash, p_kind: p?.kind ?? null, p_amount: p?.amount ?? null, p_merchant: p?.merchant ?? null,
        p_issuer: p?.issuer ?? null, p_date: p?.date ?? null, p_raw: p?.raw ?? null,
      }),
    });
    if (!res.ok) { console.error('ingest_add failed', res.status); return json({ error: 'server' }, 500); }

    const result = await res.json();
    if (result === 'unauthorized') return json({ error: 'unauthorized' }, 401);
    if (result === 'limited') return json({ error: 'too many' }, 429);
    return json({ ok: true, result });   // saved | duplicate | ignored | unregistered
  } catch {
    console.error('ingest error');       // 내용은 남기지 않는다
    return json({ error: 'server' }, 500);
  }
});
