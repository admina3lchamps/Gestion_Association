// Application installée (Android, ordinateur) : page « Pas de connexion » quand le réseau est indisponible.
// Seules les ouvertures de pages sont concernées ; les données (API) ne sont jamais mises en cache.
// Nom du cache : « org-offline-v<n> ». Les caches des versions précédentes sont supprimés à l'activation, une fois le
// nouveau cache rempli (étape d'installation).
const CACHE = 'org-offline-v1';
const OLD_CACHES = /^org-offline-/;
const OFFLINE_URL = '/offline.html';

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE).then((cache) => cache.addAll([OFFLINE_URL, '/icons/icon-192.png'])));
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(caches.keys()
    .then((keys) => Promise.all(keys.filter((k) => OLD_CACHES.test(k) && k !== CACHE).map((k) => caches.delete(k))))
    .then(() => self.clients.claim()));
});

self.addEventListener('fetch', (event) => {
  const request = event.request;
  if (request.mode === 'navigate') {
    event.respondWith(fetch(request).catch(() => caches.match(OFFLINE_URL)));
  } else if (request.url.endsWith('/icons/icon-192.png')) {
    event.respondWith(fetch(request).catch(() => caches.match(request)));
  }
});
