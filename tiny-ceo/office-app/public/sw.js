const CACHE = 'tiny-ceo-static-v1';
const PRECACHE = /* BUILD_PRECACHE */ [];
const CORE = [...new Set(['/', '/manifest.webmanifest', '/icon-192.png', '/icon-512.png', ...PRECACHE])];
self.addEventListener('install', event => event.waitUntil(
  caches.open(CACHE).then(cache => cache.addAll(CORE))
));
self.addEventListener('activate', event => event.waitUntil(
  caches.keys().then(keys => Promise.all(keys.filter(key => key.startsWith('tiny-ceo-static-') && key !== CACHE).map(key => caches.delete(key))))
));
self.addEventListener('fetch', event => {
  const url = new URL(event.request.url);
  if (event.request.method !== 'GET' || url.origin !== self.location.origin) return;
  // Never cache private office data, cookies, session or GraphQL requests.
  if (!CORE.includes(url.pathname)) return;
  if (event.request.mode === 'navigate') {
    event.respondWith(fetch(event.request).catch(async () => (await caches.match('/')) || Response.error()));
    return;
  }
  event.respondWith(caches.match(event.request).then(cached=>cached||fetch(event.request)));
});
