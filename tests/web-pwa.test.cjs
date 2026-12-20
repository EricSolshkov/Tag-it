// node --test tests/web-*.test.cjs
// Exercise the service worker against the shipped files, without a network or browser.
'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const {readFileSync} = require('node:fs');
const {join} = require('node:path');
const vm = require('node:vm');

const origin = 'https://tag.example.test';
const asset = path => readFileSync(join(__dirname, '../web', path === '/' ? 'index.html' : path));
const manifest = JSON.parse(asset('/manifest.webmanifest'));

function worker() {
  const handlers = {}, stored = new Map(), deleted = [];
  const cache = {
    async addAll(requests) {
      for (const request of requests) {
        const url = new URL(request.url);
        assert.equal(url.origin, origin);
        assert.equal(request.cache, 'reload');
        assert.equal(request.redirect, 'error');
        stored.set(url.pathname, asset(url.pathname));
      }
    },
    async match(path) {
      if (stored.has(path)) return new Response(stored.get(path));
    }
  };
  let current;
  const caches = {
    async open(key) { current = key; return cache; },
    async keys() { return [current, 'tag-it-shell-old', 'other-app']; },
    async delete(key) { deleted.push(key); }
  };
  const location = new URL('/sw.js', origin);
  const self = {
    location, clients: {claim() {}}, skipWaiting() {},
    addEventListener(type, handler) { handlers[type] = handler; }
  };
  const context = vm.createContext({
    location, self, caches, Blob, Request, Response, URL,
    importScripts(path) { vm.runInContext(asset(path).toString(), context, {filename: path}); },
    fetch() { throw new Error('Unexpected network request while offline'); }
  });
  vm.runInContext(asset('/sw.js').toString(), context, {filename: 'sw.js'});
  function lifecycle(type) {
    let pending;
    handlers[type]({waitUntil(promise) { pending = promise; }});
    return pending;
  }
  function request(path, options) {
    let response;
    handlers.fetch({
      request: new Request(new URL(path, origin), options),
      respondWith(result) { response = result; }
    });
    return response;
  }
  return {self, stored, deleted, lifecycle, request};
}

test('the installed shell covers the root page, its resources and the declared PNG icons offline', async () => {
  const {stored, deleted, lifecycle, request} = worker();
  await lifecycle('install');
  await lifecycle('activate');
  assert.deepEqual(deleted, ['tag-it-shell-old']);
  assert.equal(manifest.scope, '/');
  assert.equal(manifest.start_url, '/');
  const expected = new Set(['/', '/index.html']);
  for (const [, path] of asset('/').toString().matchAll(/(?:href|src)=["'](\/[^"']+)["']/g)) {
    expected.add(path);
  }
  for (const {src, sizes, type} of manifest.icons) {
    const png = asset(src);
    assert.equal(type, 'image/png');
    assert.equal(png.subarray(0, 8).toString('hex'), '89504e470d0a1a0a');
    assert.equal(sizes, png.readUInt32BE(16) + 'x' + png.readUInt32BE(20));
    expected.add(src);
  }
  assert.deepEqual(new Set(stored.keys()), expected);
  for (const path of [...expected, '/?draft=local']) {
    const response = await request(path);
    assert.deepEqual(Buffer.from(await response.arrayBuffer()), asset(new URL(path, origin).pathname));
  }
});

test('API requests, private files and other origins bypass the shell cache', async () => {
  const {request} = worker();
  for (const path of ['/api/health', '/api/items', '/api/items/id/image', '/data/device.key',
                      '/Pair-Tag-it.html', 'https://other.example.test/app.js']) {
    assert.equal(request(path), undefined, path);
  }
  assert.equal(request('/api/items', {method: 'POST'}), undefined);
});

test('the manifest share target accepts one local draft and rejects multiple images', async () => {
  const {self, request} = worker();
  const {action, method, enctype, params} = manifest.share_target;
  assert.equal(method, 'POST');
  assert.equal(enctype, 'multipart/form-data');
  const saved = [];
  const {prepare} = self.Drafts;
  self.Drafts = {async shared(file) { saved.push(await prepare(file)); return 'local'; }};
  const body = new FormData();
  const add = () => body.append(params.files[0].name, new Blob([asset('/icon-192.png')]), 'test.png');
  add();
  const result = await request(action, {method, body});
  assert.equal(result.status, 303);
  assert.equal(result.headers.get('location'), origin + '/?draft=local');
  assert.equal(saved[0].type, 'image/png');
  add();
  const rejected = await request(action, {method, body});
  assert.equal(rejected.headers.get('location'), origin + '/?share=failed');
  assert.equal(saved.length, 1);
});
