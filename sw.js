// boids service worker: keeps the app on the device so it flies offline.
//
// The app is a handful of static files, so the strategy is simple:
//   - install: precache the front page, the write-up, the manifest and icons
//   - fetch:   answer from the cache at once, then refresh the cache from the
//              network in the background (stale-while-revalidate), so the next
//              visit picks up a new release without anyone clearing anything
// Bump VERSION with each release to drop the old cache on activate.
// WebSockets (the lab's relay) never pass through here.
var VERSION = 'boids-2.1';
var SHELL = [
  './',
  'index.html',
  'about.html',
  'manifest.webmanifest',
  'icons/icon-192.png',
  'icons/icon-512.png',
  'icons/icon-maskable-512.png',
  'icons/apple-touch-icon.png'
];

self.addEventListener('install', function(e){
  e.waitUntil(caches.open(VERSION).then(function(c){ return c.addAll(SHELL); }));
  self.skipWaiting();
});

self.addEventListener('activate', function(e){
  e.waitUntil(caches.keys().then(function(keys){
    return Promise.all(keys.filter(function(k){ return k !== VERSION; })
                           .map(function(k){ return caches.delete(k); }));
  }).then(function(){ return self.clients.claim(); }));
});

self.addEventListener('fetch', function(e){
  var req = e.request;
  if (req.method !== 'GET' || new URL(req.url).origin !== location.origin) return;
  e.respondWith(caches.open(VERSION).then(function(cache){
    // the query string carries ?nosplash and friends, never different content
    return cache.match(req, {ignoreSearch: true}).then(function(hit){
      var net = fetch(req).then(function(res){
        if (res && res.ok && res.type === 'basic') cache.put(req, res.clone());
        return res;
      }).catch(function(){ return hit; });
      if (hit) { e.waitUntil(net); return hit; }
      return net.then(function(res){
        if (res) return res;
        if (req.mode === 'navigate') return cache.match('./');
        return Response.error();
      });
    });
  }));
});
