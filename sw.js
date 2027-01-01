// 서비스 워커: 홈 화면 앱 설치, 인터넷이 잠깐 끊겼을 때 화면 열기, 푸시 알림 받기

const CACHE = 'gagyebu-v3';
const FILES = [
  './', 'index.html', 'style.css', 'app.js', 'store.js', 'cloud-store.js', 'digest.js', 'config.js', 'sw-register.js',
  'manifest.webmanifest', 'icons/icon-192.png', 'icons/apple-touch-icon.png', 'icons/badge-96.png',
];

self.addEventListener('install', e => {
  e.waitUntil(caches.open(CACHE).then(c => c.addAll(FILES)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', e => {
  e.waitUntil(
    caches.keys()
      .then(keys => Promise.all(keys.filter(k => k !== CACHE).map(k => caches.delete(k))))
      .then(() => self.clients.claim()),
  );
});

// 앱 파일은 '인터넷 먼저, 안 되면 저장해 둔 것' → 업데이트가 바로 반영된다
// GitHub 의 중간 서버가 파일마다 최대 10분씩 옛것을 들고 있어서, 올린 직후에는 새 파일과 옛 파일이 섞여 온다.
// 주소 끝에 시각을 붙이면 중간 서버를 건너뛰고 항상 같은 판을 받는다. (저장은 원래 주소로 해서 쌓이지 않는다)
const fresh = url => { const u = new URL(url); u.searchParams.set('t', Date.now()); return fetch(u, { cache: 'no-store' }); };
self.addEventListener('fetch', e => {
  const url = new URL(e.request.url);
  if (e.request.method !== 'GET' || url.origin !== location.origin) return;
  url.hash = '';   // '#' 뒤의 일회용 번호는 저장하지 않는다
  e.respondWith(
    fresh(url)
      .then(res => {
        if (res.ok) { const copy = res.clone(); caches.open(CACHE).then(c => c.put(url, copy)); }
        return res;
      })
      .catch(() => caches.match(e.request).then(r => r || caches.match('./'))),
  );
});

// 요약 알림 받기
self.addEventListener('push', e => {
  let d = {};
  try { d = e.data ? e.data.json() : {}; } catch { d = { body: e.data && e.data.text() }; }
  e.waitUntil(self.registration.showNotification(d.title || '우리집 가계부', {
    body: d.body || '',
    icon: 'icons/icon-192.png',
    badge: 'icons/badge-96.png', // 상태표시줄용: 투명 바탕 + 흰 장부(₩) 모양
    tag: 'gagyebu-digest',
    renotify: true,
    data: { url: d.url || './' },
  }));
});

self.addEventListener('notificationclick', e => {
  e.notification.close();
  e.waitUntil(
    self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(list => {
      for (const c of list) if ('focus' in c) return c.focus();
      return self.clients.openWindow(e.notification.data?.url || './');
    }),
  );
});
