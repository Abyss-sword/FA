/* 3.5-B PWA shell 缓存 v3：按 sw.js 所在目录缓存（/mobile/ 与 /app/ 共用）；API 响应永不缓存。 */
const CACHE = 'fa-mobile-shell-v3';
const BASE = new URL('./', self.location.href).pathname;
const ASSETS = ['', 'index.html', 'styles.css', 'app.js', 'sync-core.mjs', 'sync-engine.mjs',
  'sync-store.mjs', 'cloud-model.mjs', 'cloud-app.mjs', 'manifest.webmanifest', 'icon.svg']
  .map((name) => BASE + name);

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE).then((cache) => cache.addAll(ASSETS)).then(() => self.skipWaiting()));
});
self.addEventListener('activate', (event) => {
  event.waitUntil(caches.keys().then((keys) => Promise.all(keys.filter((key) => key !== CACHE)
    .map((key) => caches.delete(key)))).then(() => self.clients.claim()));
});
self.addEventListener('fetch', (event) => {
  const request = event.request;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);
  if (url.origin !== self.location.origin) return;
  // 同步/账号 API 必须走网络，任何情况下都不缓存（含离线时）。
  if (url.pathname.startsWith('/api/')) return;
  if (request.mode === 'navigate') {
    event.respondWith(fetch(request).catch(() => caches.match(BASE + 'index.html')));
    return;
  }
  if (url.pathname.startsWith(BASE)) {
    event.respondWith(caches.match(request).then((cached) => cached || fetch(request)));
  }
});
