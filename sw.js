// Keep one local atlas, including its built-in book list, for offline launches.
const CACHE = 'readers-world-atlas-pages-v3';
const root = self.registration.scope;
const atlasURL = new URL('atlas.html', root).href;
const indexURL = new URL('index.html', root).href;
const assets = ['atlas.html', 'ledger-core.js', 'ledger-ui.js', 'ledger-ui.css', 'sheet-config.json'].map(path => new URL(path, root).href);

self.addEventListener('install', event => {
  event.waitUntil(caches.open(CACHE).then(cache => cache.addAll(assets)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', event => {
  event.waitUntil(caches.keys().then(keys => Promise.all(keys.filter(key => key.startsWith('readers-world-atlas-pages-') && key !== CACHE).map(key => caches.delete(key)))).then(() => self.clients.claim()));
});

self.addEventListener('fetch', event => {
  const request = event.request;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);
  url.search = '';
  const atlasRequest = url.href === atlasURL;
  const assetRequest = assets.includes(url.href);
  const homeNavigation = request.mode === 'navigate' && (url.href === root || url.href === indexURL);
  if (!assetRequest && !homeNavigation) return;

  event.respondWith((async () => {
    const cache = await caches.open(CACHE);
    let response;
    try {
      response = await fetch(request, {cache:'no-cache'});
      if (!response.ok) throw new Error('Atlas resource unavailable');
    } catch (error) {
      const saved = await cache.match(homeNavigation ? atlasURL : url.href);
      if (saved) return saved;
      throw error;
    }
    if (assetRequest && response.ok) {
      await cache.put(url.href, response.clone()).catch(() => {});
    }
    return response;
  })());
});


