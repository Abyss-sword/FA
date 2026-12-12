import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import {
  resolveMobileRequest,
  resolveStaticEntry,
  isSpaCandidate,
  adaptMobileAsset,
  mimeFor
} from '../lib/static-site.mjs';
import { HttpError } from '../lib/http-util.mjs';

const ROOT = path.resolve('website');

test('public static routes cover every marketing page and asset', () => {
  const expected = [
    '/', '/download', '/guide', '/changelog', '/privacy', '/feedback',
    '/feedback/thanks', '/en', '/account', '/site.css', '/site.js',
    '/account.css', '/account.js', '/icon.svg', '/robots.txt'
  ];
  for (const route of expected) {
    assert.ok(resolveStaticEntry(route), 'missing static route ' + route);
  }
  assert.equal(resolveStaticEntry('/no-such-page'), null);
});

test('/app resolves the PWA index and rejects traversal', () => {
  const root = path.resolve('src/resources/mobile');
  assert.equal(resolveMobileRequest(root, '/app').relative, 'index.html');
  assert.equal(resolveMobileRequest(root, '/app/').relative, 'index.html');
  assert.equal(resolveMobileRequest(root, '/app/sw.js').relative, 'sw.js');
  assert.equal(resolveMobileRequest(root, '/app/manifest.webmanifest').type, 'application/manifest+json; charset=utf-8');
  for (const attack of ['/app/../server.mjs', '/app/%2e%2e/server.mjs', '/app/..%2fserver.mjs', '/app/%5cserver.mjs', '/app//server.mjs', '/app/%00.js']) {
    assert.throws(() => resolveMobileRequest(root, attack), (error) => error instanceof HttpError && error.status === 404, attack);
  }
  assert.throws(() => resolveMobileRequest(null, '/app/'), (error) => error instanceof HttpError && error.status === 404);
});

test('SPA fallback only applies to /app extension-less navigation paths', () => {
  assert.equal(isSpaCandidate('/app/'), true);
  assert.equal(isSpaCandidate('/app/today'), true);
  assert.equal(isSpaCandidate('/app/app.js'), false);
  assert.equal(isSpaCandidate('/download'), false);
});

test('the shared PWA is adapted to the /app prefix without touching the desktop files', () => {
  const sw = "const ASSETS=['/mobile/','/mobile/index.html']; caches.match('/mobile/index.html');";
  const adapted = adaptMobileAsset('sw.js', Buffer.from(sw)).toString('utf8');
  assert.ok(adapted.includes("'/app/'"), adapted);
  assert.ok(adapted.includes("'/app/index.html'"), adapted);
  assert.ok(!adapted.includes('/mobile/'), adapted);
  const manifest = adaptMobileAsset('manifest.webmanifest', Buffer.from(JSON.stringify({ name: 'FA', start_url: '/mobile/', scope: '/mobile/' }))).toString('utf8');
  const parsed = JSON.parse(manifest);
  assert.equal(parsed.start_url, '/app/');
  assert.equal(parsed.scope, '/app/');
  assert.equal(parsed.name, 'FA');
  assert.equal(adaptMobileAsset('index.html', Buffer.from('<link href="styles.css">')).toString('utf8'), '<link href="styles.css">');
  assert.equal(adaptMobileAsset('broken.webmanifest', Buffer.from('{nope')).toString('utf8'), '{nope');
});

test('mime mapping covers the PWA shell formats', () => {
  assert.equal(mimeFor('x.webmanifest'), 'application/manifest+json; charset=utf-8');
  assert.equal(mimeFor('x.js'), 'text/javascript; charset=utf-8');
  assert.equal(mimeFor('x.unknown'), 'application/octet-stream');
});
