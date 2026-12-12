import test from 'node:test';
import assert from 'node:assert/strict';
import { Readable } from 'node:stream';
import {
  parseCookies,
  serializeCookie,
  isSafeReturnTo,
  escapeHtml,
  timingSafeEqualStrings,
  readJsonBody,
  isUuid,
  HttpError
} from '../lib/http-util.mjs';

test('parseCookies decodes names and values', () => {
  const cookies = parseCookies('a=1; fa_web_session=abc%2Ddef; $Path=/; malformed');
  assert.equal(cookies.a, '1');
  assert.equal(cookies.fa_web_session, 'abc-def');
  assert.equal(cookies.$Path, undefined);
});

test('serializeCookie sets HttpOnly, SameSite and Secure', () => {
  const value = serializeCookie('fa_web_session', 'abc', { maxAge: 60, secure: true, sameSite: 'Lax' });
  assert.match(value, /^fa_web_session=abc/);
  assert.match(value, /Max-Age=60/);
  assert.match(value, /Path=\//);
  assert.match(value, /HttpOnly/);
  assert.match(value, /Secure/);
  assert.match(value, /SameSite=Lax/);
});

test('isSafeReturnTo only accepts same-origin absolute paths', () => {
  assert.equal(isSafeReturnTo('/account'), '/account');
  assert.equal(isSafeReturnTo('/account?tab=devices'), '/account?tab=devices');
  assert.equal(isSafeReturnTo('//evil.test'), '/account');
  assert.equal(isSafeReturnTo('http://evil.test'), '/account');
  assert.equal(isSafeReturnTo('/\\evil'), '/account');
  assert.equal(isSafeReturnTo('/a\\b'), '/account');
  assert.equal(isSafeReturnTo(null), '/account');
});

test('escapeHtml escapes all HTML metacharacters', () => {
  assert.equal(escapeHtml('<a href="x">&\'</a>'), '&lt;a href=&quot;x&quot;&gt;&amp;&#39;&lt;/a&gt;');
});

test('timingSafeEqualStrings compares equal values only', () => {
  assert.equal(timingSafeEqualStrings('abc', 'abc'), true);
  assert.equal(timingSafeEqualStrings('abc', 'abd'), false);
  assert.equal(timingSafeEqualStrings('abc', 'ab'), false);
  assert.equal(timingSafeEqualStrings(null, 'abc'), false);
});

test('isUuid accepts UUIDs and rejects other strings', () => {
  assert.equal(isUuid('9eb4cd70-df27-49bf-a788-7365197ae4e5'), true);
  assert.equal(isUuid('not-a-uuid'), false);
});

test('readJsonBody parses an object and rejects invalid JSON/oversize/wrong content type', async () => {
  const request = (body, headers) => {
    const stream = Readable.from([Buffer.from(body)]);
    stream.headers = headers;
    return stream;
  };
  const valid = await readJsonBody(request('{"name":"x"}', { 'content-type': 'application/json' }));
  assert.deepEqual(valid, { name: 'x' });
  await assert.rejects(readJsonBody(request('{"name":', { 'content-type': 'application/json' })), HttpError);
  await assert.rejects(readJsonBody(request('[]', { 'content-type': 'application/json' })), HttpError);
  await assert.rejects(readJsonBody(request('{}', { 'content-type': 'text/plain' })), HttpError);
  await assert.rejects(readJsonBody(request('{"a":1}', { 'content-type': 'application/json' }), { limit: 2 }), HttpError);
});
