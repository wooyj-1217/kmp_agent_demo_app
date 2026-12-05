/* Static assets only. Notes and credentials remain outside CacheStorage. */
const CACHE = "yeobaek-static-v1";
const BASE = new URL("./", self.location.href);
const essential = ["./", "index.html", "composeApp.js", "sqlite-worker.js", "sql-wasm.js", "sql-wasm.wasm"];
function staticAsset(value) {
  const url = new URL(value, BASE);
  return url.origin === BASE.origin && url.pathname.startsWith(BASE.pathname) && !url.search &&
    url.pathname !== new URL("service-worker.js", BASE).pathname &&
    (url.pathname === BASE.pathname || /\.(html|js|css|wasm|woff2?|ttf|otf|png|svg|ico)$/.test(url.pathname));
}
self.addEventListener("install", event => {
  event.waitUntil(caches.open(CACHE).then(cache => cache.addAll(essential.map(path => new URL(path, BASE).href))).then(() => self.skipWaiting()));
});
self.addEventListener("activate", event => { event.waitUntil(self.clients.claim()); });
self.addEventListener("fetch", event => {
  if (event.request.method !== "GET" || !staticAsset(event.request.url)) return;
  event.respondWith((async () => {
    const cache = await caches.open(CACHE);
    const saved = await cache.match(event.request);
    if (saved) return saved;
    try {
      const response = await fetch(event.request);
      if (response.ok && response.type !== "opaque") await cache.put(event.request, response.clone());
      return response;
    } catch (error) {
      throw error;
    }
  })());
});
self.addEventListener("message", event => {
  if (event.data?.action !== "cache-assets" || !Array.isArray(event.data.urls)) return;
  event.waitUntil((async () => {
    const cache = await caches.open(CACHE);
    const urls = [...new Set(event.data.urls)].filter(value => typeof value === "string" && staticAsset(value));
    for (const url of urls) if (!await cache.match(url)) {
      const response = await fetch(url);
      if (!response.ok || response.type === "opaque") throw new Error("Static asset could not be cached");
      await cache.put(url, response);
    }
    event.ports?.[0]?.postMessage({ complete: true });
  })().catch(() => { event.ports?.[0]?.postMessage({ complete: false }); }));
});
