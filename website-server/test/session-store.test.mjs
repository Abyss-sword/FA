import test from 'node:test';
import assert from 'node:assert/strict';
import { SessionStore, assertRefreshIdentity } from '../lib/session-store.mjs';
const session = (now = 0) => ({ tokens: { access_token: 'access', refresh_token: 'refresh', id_token: 'id' },
  claims: { sub: 'a' }, idClaims: { sub: 'a' }, sid: 'sid-a', deviceKey: 'key', lastSeenAt: now, expiresAt: now + 1000 });
test('idle expiry wipes every retained sensitive reference', () => {
  let now = 0; const store = new SessionStore({ now: () => now, idleMs: 100 });
  const retained = session(); store.set('a', retained); now = 100;
  assert.equal(store.get('a'), undefined); assert.equal(retained.tokens.refresh_token, null);
  assert.equal(retained.claims, null); assert.equal(retained.closed, true);
});
test('capacity evicts the least recently used session and scrubs it', () => {
  let now = 0; const store = new SessionStore({ capacity: 2, now: () => now });
  const old = session(); store.set('a', old); now++; store.set('b', session(now));
  now++; store.set('c', session(now)); assert.equal(store.size, 2);
  assert.equal(old.tokens.access_token, null); assert.equal(store.has('a'), false);
});
test('absolute expiration is not extended by activity; periodic sweep clears idle sessions', () => {
  let now = 0; const store = new SessionStore({ now: () => now, idleMs: 5000 });
  store.set('a', session()); now = 999; assert.ok(store.get('a')); now = 1000; store.sweep();
  assert.equal(store.size, 0);
});
test('logout during refresh cannot resurrect credentials; subject and sid cannot change', () => {
  const store = new SessionStore(); const s = session(Date.now()); store.set('a', s);
  assert.doesNotThrow(() => assertRefreshIdentity(s, { sub: 'a' }, { sub: 'a', sid: 'sid-a' }));
  assert.throws(() => assertRefreshIdentity(s, { sub: 'b' }, { sub: 'b', sid: 'sid-a' }));
  assert.throws(() => assertRefreshIdentity(s, { sub: 'a' }, { sub: 'a', sid: 'sid-b' }));
  store.delete('a'); assert.throws(() => assertRefreshIdentity(s, { sub: 'a' }, { sub: 'a', sid: 'sid-a' }));
  assert.equal(s.tokens.access_token, null);
});
