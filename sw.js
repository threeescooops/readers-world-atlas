// Keep one local atlas, including its built-in book list, for offline launches.
const CACHE = 'readers-world-atlas-pages-v1';
const root = self.registration.scope;
const atlasURL = new URL('atlas.html', root).href;
const indexURL = new URL('index.html', root).href;

self.addEventListener('install', event => {
  event.waitUntil(caches.open(CACHE).then(cache => cache.add(atlasURL)));
});

self.addEventListener('fetch', event => {
  const request = event.request;
  if (request.method !== 'GET') return;
  const url = new URL(request.url);
  url.search = '';
  const atlasRequest = url.href === atlasURL;
  const homeNavigation = request.mode === 'navigate' && (url.href === root || url.href === indexURL);
  if (!atlasRequest && !homeNavigation) return;

  event.respondWith((async () => {
    const cache = await caches.open(CACHE);
    let response;
    try {
      response = await fetch(request);
    } catch (error) {
      const saved = await cache.match(atlasURL);
      if (saved) return saved;
      throw error;
    }
    if (atlasRequest && response.ok && response.headers.get('content-type')?.includes('text/html')) {
      await cache.put(atlasURL, response.clone()).catch(() => {});
    }
    return response;
  })());
});
