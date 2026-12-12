import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { createPkce, verifyJwt, parseJwt, OidcError } from '../lib/oidc.mjs';

const { privateKey, publicKey } = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 });
const jwk = publicKey.export({ format: 'jwk' });
jwk.kid = 'test-key';
jwk.alg = 'RS256';
jwk.use = 'sig';
const keys = [jwk];
const issuer = 'http://127.0.0.1:8180/realms/fitnessanalyzer';
const clientId = 'fitnessanalyzer-web';
const now = Math.floor(Date.now() / 1000);

function b64(obj) {
  return Buffer.from(JSON.stringify(obj)).toString('base64url');
}

function sign(payload, options = {}) {
  const header = Object.assign({ alg: 'RS256', typ: 'JWT', kid: 'test-key' }, options.header || {});
  const body = Object.assign({
    iss: issuer,
    aud: clientId,
    azp: clientId,
    sub: 'user-1',
    exp: now + 300,
    iat: now,
    nonce: 'nonce-1'
  }, payload || {});
  const input = b64(header) + '.' + b64(body);
  const signature = crypto.sign('RSA-SHA256', Buffer.from(input), privateKey).toString('base64url');
  return input + '.' + signature;
}

function verify(token, options = {}) {
  return verifyJwt(token, Object.assign({
    keys,
    issuer,
    audience: clientId,
    nonce: 'nonce-1',
    clockSkewSeconds: 60
  }, options));
}

test('createPkce returns a valid S256 verifier/challenge pair', () => {
  const pkce = createPkce();
  assert.match(pkce.verifier, /^[A-Za-z0-9_-]{43}$/);
  assert.equal(pkce.challenge, crypto.createHash('sha256').update(pkce.verifier).digest('base64url'));
  assert.equal(pkce.method, 'S256');
});

test('verifyJwt accepts a correctly signed id token', () => {
  const claims = verify(sign({ email: 'a@example.test' }));
  assert.equal(claims.sub, 'user-1');
  assert.equal(claims.email, 'a@example.test');
});

test('verifyJwt rejects a wrong nonce', () => {
  assert.throws(() => verify(sign({}), { nonce: 'other' }), (error) => error instanceof OidcError && error.code === 'invalid_nonce');
});

test('verifyJwt rejects a wrong issuer', () => {
  assert.throws(() => verify(sign({ iss: 'http://evil.test/realms/fitnessanalyzer' })), (error) => error.code === 'invalid_issuer');
});

test('verifyJwt rejects a wrong audience', () => {
  assert.throws(() => verify(sign({ aud: 'other-client' })), (error) => error.code === 'invalid_audience');
});

test('verifyJwt rejects an expired token', () => {
  assert.throws(() => verify(sign({ exp: now - 120 })), (error) => error.code === 'expired');
});

test('verifyJwt rejects a token without a subject', () => {
  assert.throws(() => verify(sign({ sub: '' })), (error) => error.code === 'invalid_subject');
});

test('verifyJwt rejects an access token issued to another client', () => {
  assert.throws(() => verify(sign({ aud: 'account', azp: 'another-client' }), {
    audience: null,
    requireAudience: false,
    azp: clientId,
    requireAzp: true,
    nonce: null
  }), (error) => error.code === 'invalid_azp');
});

test('verifyJwt accepts a Keycloak access token with aud=account and matching azp', () => {
  const claims = verify(sign({ aud: 'account', azp: clientId, nonce: undefined }), {
    audience: null,
    requireAudience: false,
    azp: clientId,
    requireAzp: true,
    nonce: null
  });
  assert.equal(claims.sub, 'user-1');
});

test('verifyJwt reports an unknown kid so the caller can refresh JWKS', () => {
  assert.throws(() => verify(sign({}, { header: { kid: 'rotated' } })), (error) => error.code === 'unknown_kid');
});

test('verifyJwt rejects an unsigned/none algorithm', () => {
  const header = { alg: 'none', typ: 'JWT' };
  const body = { iss: issuer, aud: clientId, sub: 'user-1', exp: now + 60 };
  const token = Buffer.from(JSON.stringify(header)).toString('base64url') + '.' +
    Buffer.from(JSON.stringify(body)).toString('base64url') + '.';
  assert.throws(() => verify(token), (error) => error.code === 'unsupported_alg');
});

test('parseJwt rejects malformed compact tokens', () => {
  assert.throws(() => parseJwt('not-a-jwt'), (error) => error.code === 'invalid_token');
});
