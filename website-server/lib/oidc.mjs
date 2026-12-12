import crypto from 'node:crypto';

/** OIDC / JWT error with a stable code that never contains token material. */
export class OidcError extends Error {
  constructor(code, message) {
    super(message);
    this.name = 'OidcError';
    this.code = code;
  }
}

export function base64url(value) {
  return Buffer.from(value).toString('base64url');
}

export function randomToken(bytes = 32) {
  return base64url(crypto.randomBytes(bytes));
}

/** Creates an RFC 7636 S256 PKCE verifier/challenge pair. */
export function createPkce() {
  const verifier = randomToken(32);
  const challenge = base64url(crypto.createHash('sha256').update(verifier).digest());
  return { verifier, challenge, method: 'S256' };
}

export function parseJwt(token) {
  if (typeof token !== 'string') throw new OidcError('invalid_token', 'Token is not a string');
  const parts = token.split('.');
  if (parts.length !== 3) throw new OidcError('invalid_token', 'Token is not a compact JWT');
  let header;
  let payload;
  try {
    header = JSON.parse(Buffer.from(parts[0], 'base64url').toString('utf8'));
    payload = JSON.parse(Buffer.from(parts[1], 'base64url').toString('utf8'));
  } catch {
    throw new OidcError('invalid_token', 'Token header or payload is not JSON');
  }
  return {
    header,
    payload,
    signingInput: parts[0] + '.' + parts[1],
    signature: Buffer.from(parts[2], 'base64url')
  };
}

export function jwkToKey(jwk) {
  if (!jwk || jwk.kty !== 'RSA') {
    throw new OidcError('unsupported_key', 'Only RSA JWKs are accepted by the local BFF');
  }
  return crypto.createPublicKey({ key: jwk, format: 'jwk' });
}

function audienceContains(aud, expected) {
  if (Array.isArray(aud)) return aud.includes(expected);
  return aud === expected;
}

/**
 * Verifies signature and OIDC claims for an ID token or access token.
 * Throws OidcError with code "unknown_kid" when the JWKS cache is stale, so callers can refetch.
 */
export function verifyJwt(token, options) {
  const {
    keys,
    issuer,
    audience = null,
    requireAudience = true,
    azp = null,
    requireAzp = false,
    nonce = null,
    clockSkewSeconds = 60,
    nowMs = Date.now()
  } = options || {};
  if (!Array.isArray(keys) || keys.length === 0) throw new OidcError('no_keys', 'No JWK keys available');
  const parsed = parseJwt(token);
  const header = parsed.header || {};
  if (header.alg !== 'RS256') {
    throw new OidcError('unsupported_alg', 'Only RS256 tokens are accepted');
  }
  const candidates = header.kid
    ? keys.filter((jwk) => jwk && jwk.kid === header.kid)
    : keys.slice();
  if (candidates.length === 0) {
    throw new OidcError('unknown_kid', 'No JWK matches the token kid');
  }
  let verified = false;
  for (const jwk of candidates) {
    try {
      const key = jwkToKey(jwk);
      if (crypto.verify('RSA-SHA256', Buffer.from(parsed.signingInput), key, parsed.signature)) {
        verified = true;
        break;
      }
    } catch {
      // Try the next compatible key.
    }
  }
  if (!verified) throw new OidcError('invalid_signature', 'Token signature is invalid');

  const claims = parsed.payload || {};
  if (claims.iss !== issuer) throw new OidcError('invalid_issuer', 'Token issuer is not the configured issuer');
  if (requireAudience) {
    if (audience === null) throw new OidcError('invalid_audience', 'Audience validation is required');
    const accepted = Array.isArray(audience) ? audience : [audience];
    const actual = Array.isArray(claims.aud) ? claims.aud : [claims.aud];
    if (!actual.some((value) => accepted.includes(value))) {
      throw new OidcError('invalid_audience', 'Token audience does not contain the web client');
    }
  }
  if (azp && claims.azp && claims.azp !== azp) {
    throw new OidcError('invalid_azp', 'Token authorized party does not match the web client');
  }
  if (requireAzp && (!azp || claims.azp !== azp)) {
    throw new OidcError('invalid_azp', 'Token authorized party is missing or does not match the web client');
  }
  const nowSeconds = nowMs / 1000;
  if (typeof claims.exp !== 'number' || !Number.isFinite(claims.exp)) {
    throw new OidcError('invalid_exp', 'Token has no numeric expiration');
  }
  if (claims.exp + clockSkewSeconds < nowSeconds) throw new OidcError('expired', 'Token is expired');
  if (typeof claims.nbf === 'number' && claims.nbf > nowSeconds + clockSkewSeconds) {
    throw new OidcError('not_yet_valid', 'Token is not valid yet');
  }
  if (typeof claims.iat === 'number' && claims.iat > nowSeconds + 120) {
    throw new OidcError('invalid_iat', 'Token was issued in the future');
  }
  if (typeof claims.sub !== 'string' || !claims.sub.trim()) {
    throw new OidcError('invalid_subject', 'Token has no subject');
  }
  if (nonce !== null && claims.nonce !== nonce) {
    throw new OidcError('invalid_nonce', 'ID token nonce does not match the login request');
  }
  return claims;
}

export async function fetchJson(url, options = {}) {
  const timeoutMs = options.timeoutMs || 5000;
  const fetchImpl = options.fetchImpl || globalThis.fetch;
  let response;
  try {
    response = await fetchImpl(url, {
      method: 'GET',
      headers: { Accept: 'application/json' },
      signal: AbortSignal.timeout(timeoutMs)
    });
  } catch (error) {
    throw new OidcError('network_error', 'Network request failed: ' + (error && error.name ? error.name : 'error'));
  }
  const text = await response.text();
  let body = null;
  if (text) {
    try {
      body = JSON.parse(text);
    } catch {
      throw new OidcError('invalid_json', 'Endpoint returned non-JSON content (HTTP ' + response.status + ')');
    }
  }
  if (!response.ok) {
    throw new OidcError('http_' + response.status, 'Endpoint returned HTTP ' + response.status);
  }
  return { status: response.status, body, headers: response.headers };
}
