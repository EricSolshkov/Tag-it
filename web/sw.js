'use strict';
importScripts('/drafts.js');
const CACHE='tag-it-shell-dev';
const STATIC=['/','/index.html','/style.css','/app.js','/drafts.js','/manifest.webmanifest','/icon-192.png','/icon-512.png'];
self.addEventListener('install',e=>e.waitUntil((async()=>{
  const cache=await caches.open(CACHE);
  await cache.addAll(STATIC.map(path=>new Request(new URL(path,self.location.origin),{cache:'reload',redirect:'error'})));
  await self.skipWaiting();
})()));
self.addEventListener('activate',e=>e.waitUntil((async()=>{
  const keys=await caches.keys();
  await Promise.all(keys.filter(k=>k.startsWith('tag-it-shell-')&&k!==CACHE).map(k=>caches.delete(k)));
  await self.clients.claim();
})()));
async function receive(req){
  const dest=new URL('/',location.origin);
  try {
    const files=(await req.formData()).getAll('image');
    if(files.length!==1 || !(files[0] instanceof Blob)) throw new Error();
    dest.searchParams.set('draft',await self.Drafts.shared(files[0]));
  } catch(e) { dest.searchParams.set('share','failed'); }
  return Response.redirect(dest.href,303);
}
self.addEventListener('fetch',event=>{
  const req=event.request, u=new URL(req.url);
  if(u.origin!==location.origin) return;
  if(req.method==='POST' && u.pathname==='/share-target'){
    event.respondWith(receive(req));
    return;
  }
  // Only static, public shell files go through the offline cache. API calls stay network-only.
  if(req.method!=='GET' || !STATIC.includes(u.pathname)) return;
  event.respondWith((async()=>{
    const cache=await caches.open(CACHE);
    const hit=await cache.match(u.pathname);
    return hit || fetch(req);
  })());
});
