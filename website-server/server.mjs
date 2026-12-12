#!/usr/bin/env node
/**
 * FitnessAnalyzer website BFF (local development only).
 *
 * - OIDC Authorization Code + PKCE (S256) with a confidential web client.
 * - Access / refresh / ID tokens live ONLY in this process's memory.
 * - The browser gets one HttpOnly + SameSite=Lax session cookie; no token ever reaches JS,
 *   localStorage, sessionStorage, HTML or URL fragments.
 * - Proxies the Cloud Server API with the server-held access token.
 *
 * No external dependencies. Node 24+ (built-in http/fetch/crypto).
 */
import http from 'node:http';
import https from 'node:https';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { loadConfig, ConfigError } from './lib/config.mjs';
import { createPkce, randomToken, verifyJwt, fetchJson, OidcError } from './lib/oidc.mjs';
import {
  HttpError,
  parseCookies,
  serializeCookie,
  isSafeReturnTo,
  escapeHtml,
  timingSafeEqualStrings,
  readRawBody,
  readJsonBody,
  readUrlEncodedBody,
  isUuid
} from './lib/http-util.mjs';
import { getReleases, findRelease, findLatestRelease, formatReleaseSize, isSafeReleaseId } from './lib/releases.mjs';
import {
  FEEDBACK_CATEGORIES,
  FEEDBACK_CATEGORY_LABELS,
  FeedbackRateLimiter,
  validateFeedbackBody,
  buildFeedbackRecord,
  appendFeedback,
  notifyFeedback,
  clientKey
} from './lib/feedback.mjs';
import {
  matchSyncRoute,
  resolveDeviceKey,
  sanitizeWorkspaces,
  assertWorkspaceMember,
  mapUpstreamError,
  SYNC_PUSH_MAX_BYTES
} from './lib/sync-proxy.mjs';
import { resolveStaticEntry, resolveMobileRequest, isSpaCandidate, mimeFor, adaptMobileAsset } from './lib/static-site.mjs';

import { SessionStore, assertRefreshIdentity } from './lib/session-store.mjs';

let config;
try {
  config = loadConfig();
} catch (error) {
  console.error('[website-bff] configuration error: ' + (error && error.message ? error.message : String(error)));
  process.exit(2);
}

const sessions = new SessionStore({ capacity: config.maxSessions, idleMs: config.sessionIdleMs });
const feedbackLimiter = new FeedbackRateLimiter({ maxPerHour: config.feedback.perHour });
const feedbackSalt = crypto.randomBytes(16).toString('hex');
const sweepTimer = setInterval(() => { sessions.sweep(); cleanupPendingLogins(); }, 60000);
sweepTimer.unref();
const pendingLogins = new Map();
const startedAt = Date.now();
const SERVICE_VERSION = '3.5.0-beta';
const MAX_SESSIONS = 500;
const MAX_PENDING_LOGINS = 200;
const PROFILE_FIELDS = { displayName: 200, locale: 35, timezone: 64 };

let metadataCache = null;
let metadataFetchedAt = 0;
let metadataPromise = null;
let jwksCache = null;
let jwksFetchedAt = 0;
let jwksPromise = null;

function log(fields) {
  try {
    const record = Object.assign({ ts: new Date().toISOString(), service: 'website-bff' }, fields);
    console.log(JSON.stringify(record));
  } catch {
    console.log('[website-bff] log serialization failure');
  }
}

function maskEmail(email) {
  const value = String(email || '');
  const at = value.indexOf('@');
  if (at <= 0) return '';
  const local = value.slice(0, at);
  const domain = value.slice(at + 1);
  return (local.length <= 2 ? local.slice(0, 1) + '***' : local.slice(0, 2) + '***') + '@' + domain;
}

class ServiceUnavailable extends HttpError {
  constructor(message, details = null) {
    super(503, 'service_unavailable', message || '服务暂不可用，请稍后重试', details);
    this.name = 'ServiceUnavailable';
  }
}

// ---------------------------------------------------------------------------
// OIDC discovery / JWKS
// ---------------------------------------------------------------------------

async function getMetadata(force = false) {
  const now = Date.now();
  if (!force && metadataCache && now - metadataFetchedAt < 5 * 60 * 1000) return metadataCache;
  if (metadataPromise) return metadataPromise;
  metadataPromise = (async () => {
    try {
      const result = await fetchJson(config.issuer + '/.well-known/openid-configuration', {
        timeoutMs: 5000
      });
      const body = result.body;
      if (!body || body.issuer !== config.issuer) {
        throw new OidcError('discovery_issuer_mismatch', 'Discovery issuer mismatch');
      }
      for (const field of ['authorization_endpoint', 'token_endpoint', 'jwks_uri', 'end_session_endpoint', 'revocation_endpoint']) {
        if (typeof body[field] !== 'string' || !body[field]) {
          throw new OidcError('discovery_incomplete', 'Discovery is missing ' + field);
        }
      }
      metadataCache = body;
      metadataFetchedAt = Date.now();
      log({ event: 'oidc_discovery_ok', issuer: body.issuer });
      return body;
    } catch (error) {
      log({
        event: 'oidc_discovery_failed',
        code: error && error.code ? error.code : 'error',
        message: error && error.message ? String(error.message).slice(0, 160) : 'unknown'
      });
      throw new ServiceUnavailable('账号服务暂不可用（Keycloak 不可达）');
    } finally {
      metadataPromise = null;
    }
  })();
  return metadataPromise;
}

async function getJwks(force = false) {
  if (!force && jwksCache && Date.now() - jwksFetchedAt < 10 * 60 * 1000) return jwksCache;
  if (jwksPromise) return jwksPromise;
  jwksPromise = (async () => {
    const metadata = await getMetadata();
    try {
      const result = await fetchJson(metadata.jwks_uri, { timeoutMs: 5000 });
      const keys = result.body && Array.isArray(result.body.keys) ? result.body.keys : null;
      if (!keys || keys.length === 0) throw new OidcError('jwks_empty', 'JWKS has no keys');
      jwksCache = keys;
      jwksFetchedAt = Date.now();
      return keys;
    } catch (error) {
      log({ event: 'jwks_fetch_failed', code: error && error.code ? error.code : 'error' });
      throw new ServiceUnavailable('账号服务暂不可用（无法校验登录令牌）');
    } finally {
      jwksPromise = null;
    }
  })();
  return jwksPromise;
}

async function verifyToken(token, options = {}) {
  let keys = await getJwks(false);
  const kind = options.kind === 'access' ? 'access' : 'id';
  const verify = () => verifyJwt(token, {
    keys,
    issuer: config.issuer,
    audience: kind === 'id' ? config.clientId : null,
    requireAudience: kind === 'id',
    azp: config.clientId,
    requireAzp: kind === 'access',
    nonce: options.nonce === undefined ? null : options.nonce,
    clockSkewSeconds: config.clockSkewSeconds
  });
  try {
    return verify();
  } catch (error) {
    if (error instanceof OidcError && error.code === 'unknown_kid') {
      keys = await getJwks(true);
      return verify();
    }
    throw error;
  }
}

// ---------------------------------------------------------------------------
// Token endpoint / revocation
// ---------------------------------------------------------------------------

async function tokenRequest(params, context) {
  const metadata = await getMetadata();
  let response;
  try {
    response = await fetch(metadata.token_endpoint, {
      method: 'POST',
      headers: {
        Accept: 'application/json',
        'Content-Type': 'application/x-www-form-urlencoded',
        'User-Agent': config.userAgent
      },
      body: new URLSearchParams(params).toString(),
      signal: AbortSignal.timeout(config.httpTimeoutMs)
    });
  } catch {
    throw new ServiceUnavailable('账号服务暂不可用（令牌端点不可达）');
  }
  const text = await response.text();
  let body = null;
  if (text) {
    try {
      body = JSON.parse(text);
    } catch {
      body = null;
    }
  }
  if (!response.ok) {
    const oauthError = body && typeof body.error === 'string' ? body.error : 'http_' + response.status;
    log({
      event: context === 'refresh' ? 'token_refresh_rejected' : 'token_exchange_rejected',
      status: response.status,
      oauth_error: oauthError
    });
    if (context === 'refresh') {
      throw new HttpError(401, 'session_expired', '登录已过期，请重新登录', { loginUrl: '/login?returnTo=/account' });
    }
    throw new HttpError(400, 'oidc_token_error', '登录凭证交换失败，请重新登录');
  }
  return body;
}

async function exchangeCode(code, verifier) {
  const tokens = await tokenRequest({
    grant_type: 'authorization_code',
    code,
    redirect_uri: config.redirectUri,
    client_id: config.clientId,
    client_secret: config.clientSecret,
    code_verifier: verifier
  }, 'exchange');
  if (!tokens || typeof tokens.access_token !== 'string' || typeof tokens.id_token !== 'string') {
    throw new HttpError(502, 'oidc_response_invalid', '身份服务返回的令牌不完整');
  }
  if (typeof tokens.token_type !== 'string' || tokens.token_type.toLowerCase() !== 'bearer') {
    throw new HttpError(502, 'oidc_response_invalid', '身份服务返回了不支持的令牌类型');
  }
  return tokens;
}

async function revokeToken(token, hint) {
  if (!token) return 'no_token';
  try {
    const metadata = await getMetadata();
    if (!metadata.revocation_endpoint) return 'unsupported';
    const body = new URLSearchParams({
      token,
      token_type_hint: hint,
      client_id: config.clientId,
      client_secret: config.clientSecret
    }).toString();
    const response = await fetch(metadata.revocation_endpoint, {
      method: 'POST',
      headers: {
        Accept: 'application/json',
        'Content-Type': 'application/x-www-form-urlencoded',
        'User-Agent': config.userAgent
      },
      body,
      signal: AbortSignal.timeout(config.httpTimeoutMs)
    });
    await response.text().catch(() => '');
    return response.ok ? 'ok' : 'http_' + response.status;
  } catch (error) {
    log({ event: 'token_revocation_failed', hint, error: error && error.code ? error.code : 'error' });
    return 'error';
  }
}

// ---------------------------------------------------------------------------
// Session store (memory only)
// ---------------------------------------------------------------------------

function appendSetCookie(res, cookie) {
  const existing = res.getHeader('Set-Cookie');
  if (!existing) {
    res.setHeader('Set-Cookie', [cookie]);
  } else if (Array.isArray(existing)) {
    res.setHeader('Set-Cookie', existing.concat(cookie));
  } else {
    res.setHeader('Set-Cookie', [String(existing), cookie]);
  }
}

function setSessionCookie(res, sessionId) {
  appendSetCookie(res, serializeCookie(config.sessionCookieName, sessionId, {
    maxAge: Math.floor(config.sessionTtlMs / 1000),
    httpOnly: true,
    secure: config.cookieSecure,
    sameSite: 'Lax',
    path: '/'
  }));
}

function setOauthCookie(res, state) {
  appendSetCookie(res, serializeCookie(config.oauthCookieName, state, {
    maxAge: Math.floor(config.authFlowTtlMs / 1000),
    httpOnly: true,
    secure: config.cookieSecure,
    sameSite: 'Lax',
    path: '/'
  }));
}

function clearCookie(res, name) {
  appendSetCookie(res, serializeCookie(name, '', {
    maxAge: 0,
    httpOnly: true,
    secure: config.cookieSecure,
    sameSite: 'Lax',
    path: '/'
  }));
}

function lookupSession(req) {
  const cookies = parseCookies(req.headers.cookie);
  const sessionId = cookies[config.sessionCookieName];
  if (!sessionId) return null;
  const session = sessions.get(sessionId);
  if (!session) return null;
  if (Date.now() > session.expiresAt) {
    sessions.delete(sessionId);
    return null;
  }
  session.lastSeenAt = Date.now();
  return { id: sessionId, session };
}

function requireSession(req, res) {
  const found = lookupSession(req);
  if (!found) {
    clearCookie(res, config.sessionCookieName);
    throw new HttpError(401, 'unauthenticated', '请先登录', { loginUrl: '/login?returnTo=/account' });
  }
  return found;
}

function createSession(tokens, idClaims, accessClaims, priorDeviceKey = null) {
  if (!accessClaims.sid || idClaims.sid && accessClaims.sid !== idClaims.sid) throw new HttpError(400, 'missing_session_identity', '登录响应缺少有效会话信息');
  const sessionId = randomToken(32);
  const expiresIn = Number.isFinite(tokens.expires_in) ? Number(tokens.expires_in) : 300;
  const accessExpiresAt = typeof accessClaims.exp === 'number'
    ? accessClaims.exp * 1000
    : Date.now() + expiresIn * 1000;
  const session = {
    id: sessionId,
    tokens: {
      access_token: tokens.access_token,
      refresh_token: typeof tokens.refresh_token === 'string' ? tokens.refresh_token : null,
      id_token: tokens.id_token,
      expires_at: accessExpiresAt
    },
    claims: {
      sub: idClaims.sub,
      email: typeof idClaims.email === 'string' ? idClaims.email : null,
      email_verified: idClaims.email_verified === true,
      name: typeof idClaims.name === 'string' ? idClaims.name : null,
      preferred_username: typeof idClaims.preferred_username === 'string' ? idClaims.preferred_username : null
    },
    idClaims,
    deviceKey: priorDeviceKey || crypto.randomUUID(),
    createdAt: Date.now(),
    lastSeenAt: Date.now(),
    expiresAt: Date.now() + config.sessionTtlMs,
    sid: accessClaims.sid,
    closed: false,
    refreshPromise: null
  };
  sessions.set(sessionId, session);

  return sessionId;
}

function expireSession(ctx) {
  sessions.delete(ctx.id);
  clearCookie(ctx.res, config.sessionCookieName);
}

async function refreshSession(ctx) {
  const session = ctx.session;
  if (session.refreshPromise) return session.refreshPromise;
  if (!session.tokens.refresh_token) {
    expireSession(ctx);
    throw new HttpError(401, 'session_expired', '登录已过期，请重新登录', { loginUrl: '/login?returnTo=/account' });
  }
  session.refreshPromise = (async () => {
    try {
      const tokens = await tokenRequest({
        grant_type: 'refresh_token',
        refresh_token: session.tokens.refresh_token,
        client_id: config.clientId,
        client_secret: config.clientSecret
      }, 'refresh');
      if (!tokens || typeof tokens.access_token !== 'string') {
        throw new HttpError(401, 'session_expired', '登录已过期，请重新登录', { loginUrl: '/login?returnTo=/account' });
      }
      const accessClaims = await verifyToken(tokens.access_token, { nonce: null, kind: 'access' });
      let idClaims = session.idClaims;
      if (typeof tokens.id_token === 'string') {
        idClaims = await verifyToken(tokens.id_token, { nonce: null });
      }
      if (!idClaims || idClaims.sub !== accessClaims.sub) {
        throw new HttpError(401, 'session_expired', '登录已过期，请重新登录', { loginUrl: '/login?returnTo=/account' });
      }
      try { assertRefreshIdentity(session, idClaims, accessClaims); } catch {
        await revokeToken(tokens.refresh_token, "refresh_token");
        throw new HttpError(401, "session_expired", "登录已过期，请重新登录");
      }
      const expiresIn = Number.isFinite(tokens.expires_in) ? Number(tokens.expires_in) : 300;
      session.tokens.access_token = tokens.access_token;
      session.tokens.id_token = typeof tokens.id_token === 'string' ? tokens.id_token : session.tokens.id_token;
      session.tokens.refresh_token = typeof tokens.refresh_token === 'string' ? tokens.refresh_token : session.tokens.refresh_token;
      session.tokens.expires_at = typeof accessClaims.exp === 'number'
        ? accessClaims.exp * 1000
        : Date.now() + expiresIn * 1000;
      session.idClaims = idClaims;
      session.claims = {
        sub: idClaims.sub,
        email: typeof idClaims.email === 'string' ? idClaims.email : null,
        email_verified: idClaims.email_verified === true,
        name: typeof idClaims.name === 'string' ? idClaims.name : null,
        preferred_username: typeof idClaims.preferred_username === 'string' ? idClaims.preferred_username : null
      };
      log({ event: 'token_refreshed', masked_email: maskEmail(session.claims.email) });
      return session;
    } catch (error) {
      if (error instanceof HttpError && error.status === 401) {
        expireSession(ctx);
      }
      throw error;
    } finally {
      session.refreshPromise = null;
    }
  })();
  return session.refreshPromise;
}

async function ensureAccessToken(ctx) {
  if (ctx.session.closed) throw new HttpError(401, "session_expired", "请重新登录");
  if (ctx.session.tokens.expires_at > Date.now() + 30 * 1000) return;
  await refreshSession(ctx);
}

// ---------------------------------------------------------------------------
// Cloud Server client (server-side Bearer token only)
// ---------------------------------------------------------------------------

async function cloudRequest(ctx, method, requestPath, body, options = {}) {
  await ensureAccessToken(ctx);
  const call = async () => {
    const headers = {
      Accept: 'application/json',
      Authorization: 'Bearer ' + ctx.session.tokens.access_token,
      'User-Agent': config.userAgent,
      'X-Client-Version': '3.5.0',
      'X-Client-Platform': 'BROWSER',
      'X-Device-Key': options.deviceKey || ctx.session.deviceKey
    };
    if (options.headers && typeof options.headers === 'object') {
      for (const [name, value] of Object.entries(options.headers)) {
        if (typeof value === 'string') headers[name] = value;
      }
    }
    if (body !== undefined || options.rawBody !== undefined) headers['Content-Type'] = 'application/json';
    try {
      return await fetch(config.cloudApiBase + requestPath, {
        method,
        headers,
        body: options.rawBody !== undefined
          ? options.rawBody
          : (body === undefined ? undefined : JSON.stringify(body)),
        signal: AbortSignal.timeout(options.timeoutMs || config.cloudTimeoutMs)
      });
    } catch {
      throw new ServiceUnavailable('云服务暂不可用，请稍后重试');
    }
  };
  let response = await call();
  if (response.status === 401 && options.allowRefresh !== false) {
    await refreshSession(ctx);
    response = await call();
    if (response.status === 401) {
      expireSession(ctx);
      throw new HttpError(401, 'unauthenticated', '登录状态已失效，请重新登录', { loginUrl: '/login?returnTo=/account' });
    }
  }
  const text = await response.text();
  let data = null;
  if (text) {
    try {
      data = JSON.parse(text);
    } catch {
      data = null;
    }
  }
  if (!response.ok) {
    const code = data && typeof data.code === 'string' ? data.code : 'cloud_error';
    const message = data && typeof data.message === 'string'
      ? data.message
      : 'Cloud Server 请求失败（HTTP ' + response.status + '）';
    const requestId = data && data.requestId
      ? String(data.requestId)
      : (response.headers.get('x-request-id') || null);
    const details = {};
    if (requestId) details.cloudRequestId = requestId;
    if (response.status === 429) {
      const header = Number(response.headers.get('retry-after'));
      details.retryAfterSeconds = Number.isFinite(header) && header > 0 ? Math.ceil(header) : 60;
    }
    throw new HttpError(response.status, code, message, Object.keys(details).length ? details : null);
  }
  return { status: response.status, data, headers: response.headers };
}

// ---------------------------------------------------------------------------
// HTTP helpers
// ---------------------------------------------------------------------------

function securityHeaders(res) {
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('X-Frame-Options', 'DENY');
  res.setHeader('Referrer-Policy', 'strict-origin-when-cross-origin');
  res.setHeader('Permissions-Policy', 'camera=(), microphone=(), geolocation=()');
  res.setHeader('Cross-Origin-Resource-Policy', 'same-origin');
  res.setHeader('X-Permitted-Cross-Domain-Policies', 'none');
  res.setHeader('Content-Security-Policy',
    "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; worker-src 'self'; manifest-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
}

function applyTransportHeaders(req, res) {
  const forwarded = String(req.headers['x-forwarded-proto'] || '').split(',')[0].trim().toLowerCase();
  if (config.production || forwarded === 'https') {
    res.setHeader('Strict-Transport-Security', 'max-age=31536000');
  }
}

function respond(res, status, headers, body) {
  res.statusCode = status;
  for (const [name, value] of Object.entries(headers || {})) {
    if (value !== undefined && value !== null) res.setHeader(name, value);
  }
  if (body === undefined || body === null) {
    res.end();
  } else {
    res.end(body);
  }
}

function sendJson(res, status, payload, extraHeaders) {
  const body = JSON.stringify(payload);
  respond(res, status, Object.assign({
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store'
  }, extraHeaders || {}), body);
}

function sendHtml(res, status, html, extraHeaders) {
  respond(res, status, Object.assign({
    'Content-Type': 'text/html; charset=utf-8',
    'Content-Length': Buffer.byteLength(html),
    'Cache-Control': 'no-store'
  }, extraHeaders || {}), html);
}

function enforceSameOrigin(req, options = {}) {
  const origin = req.headers.origin;
  const site = req.headers['sec-fetch-site'];
  // Chrome may send Origin: null for a same-origin form POST from a page whose
  // Referrer-Policy is no-referrer. The logout form is a low-impact, same-site
  // action; allow that only when the browser explicitly marks it same-origin.
  if (origin === 'null' && options.allowNullOrigin && site === 'same-origin') {
    return;
  }
  if (origin && origin !== config.origin) {
    throw new HttpError(403, 'origin_not_allowed', '请求来源不被允许');
  }
  if (site && site !== 'same-origin' && site !== 'none') {
    throw new HttpError(403, 'origin_not_allowed', '跨站请求不被允许');
  }
}

function renderErrorPage(res, status, title, message, options = {}) {
  const requestId = options.requestId ? '<p class="meta">请求 ID：' + escapeHtml(options.requestId) + '</p>' : '';
  const actions = [];
  if (options.showLogin !== false) {
    actions.push('<a class="btn primary" href="/login?returnTo=/account">登录</a>');
  }
  actions.push('<a class="btn" href="/">返回官网首页</a>');
  const html = '<!doctype html><html lang="zh-CN"><head><meta charset="utf-8">' +
    '<meta name="viewport" content="width=device-width,initial-scale=1"><title>' + escapeHtml(title) + ' — FitnessAnalyzer</title>' +
    '<style>:root{--bg:#101413;--surface:#171d1b;--panel:#1c2421;--ink:#f0f5f0;--muted:#a3b2a9;--line:#303d36;--accent:#b9f76b;--accentink:#17220c;color-scheme:dark}' +
    'html[data-theme=light]{--bg:#f4f6f0;--surface:#fff;--panel:#f2f5ee;--ink:#19251c;--muted:#536458;--line:#d5dfd3;--accent:#427d19;--accentink:#fff;color-scheme:light}' +
    '*{box-sizing:border-box}body{margin:0;min-height:100vh;display:grid;place-items:center;background:var(--bg);color:var(--ink);font-family:Inter,"Segoe UI","Microsoft YaHei",sans-serif;line-height:1.6;padding:24px}' +
    '.card{width:min(560px,100%);background:var(--surface);border:1px solid var(--line);border-radius:16px;padding:34px;box-shadow:0 24px 70px #0004}' +
    '.mark{width:36px;height:36px;background:var(--accent);color:var(--accentink);display:grid;place-items:center;border-radius:9px;font-weight:900;font-style:italic;margin-bottom:18px}' +
    '.eyebrow{font-size:11px;letter-spacing:2px;font-weight:750;color:var(--accent);text-transform:uppercase}' +
    'h1{font-size:28px;letter-spacing:-.03em;margin:8px 0 10px}p{color:var(--muted);margin:0 0 18px}' +
    '.meta{font-size:12px}.actions{display:flex;gap:10px;flex-wrap:wrap;margin-top:24px}' +
    '.btn{display:inline-flex;align-items:center;justify-content:center;border:1px solid var(--line);background:var(--surface);color:var(--ink);border-radius:9px;padding:11px 18px;font-size:14px;font-weight:650;text-decoration:none}' +
    '.btn.primary{background:var(--accent);color:var(--accentink);border-color:transparent}</style></head><body>' +
    '<main class="card"><div class="mark">FA</div><div class="eyebrow">ACCOUNT</div><h1>' + escapeHtml(title) + '</h1><p>' + escapeHtml(message) + '</p>' + requestId +
    '<div class="actions">' + actions.join('') + '</div></main></body></html>';
  sendHtml(res, status, html);
}

function renderServiceUnavailable(res, message, requestId) {
  renderErrorPage(res, 503, '账号服务暂不可用', message || '身份服务当前不可达。请稍后重试；本地开发环境请确认 Keycloak 已启动。', {
    requestId,
    showLogin: true
  });
}

function mapOauthError(errorCode) {
  switch (errorCode) {
    case 'access_denied':
      return '你已取消登录，或当前账号没有访问权限。';
    case 'invalid_scope':
      return '登录请求的权限范围无效。';
    case 'server_error':
    case 'temporarily_unavailable':
      return '身份服务暂时不可用，请稍后重试。';
    default:
      return '登录未完成，请重试。';
  }
}

// ---------------------------------------------------------------------------
// Static pages
// ---------------------------------------------------------------------------

function serveStatic(req, res, entry) {
  const filePath = path.join(config.websiteDir, entry.file);
  let data;
  try {
    data = fs.readFileSync(filePath);
  } catch {
    renderErrorPage(res, 404, '页面不存在', '请求的页面不存在。', { showLogin: false });
    return;
  }
  const isAsset = entry.type !== 'text/html; charset=utf-8';
  respond(res, 200, {
    'Content-Type': entry.type,
    'Content-Length': data.length,
    'Cache-Control': isAsset ? 'public, max-age=300' : 'no-store'
  }, req.method === 'HEAD' ? undefined : data);
}

function contentDisposition(filename) {
  const ascii = String(filename).replace(/[^\x20-\x7e]/g, '_').replace(/["\\]/g, '_');
  const encoded = encodeURIComponent(String(filename)).replace(/'/g, '%27');
  return 'attachment; filename="' + ascii + '"; filename*=UTF-8\'\'' + encoded;
}

function parseRangeHeader(value, size) {
  if (!value) return null;
  const match = /^bytes=(\d*)-(\d*)$/.exec(String(value).trim());
  if (!match) return { invalid: true };
  let start = match[1] === '' ? null : Number(match[1]);
  let end = match[2] === '' ? null : Number(match[2]);
  if (start === null && end === null) return { invalid: true };
  if (start === null) {
    const suffix = end;
    if (!Number.isSafeInteger(suffix) || suffix <= 0) return { invalid: true };
    start = Math.max(0, size - suffix);
    end = size - 1;
  } else {
    if (!Number.isSafeInteger(start) || start < 0 || start >= size) return { invalid: true };
    if (end === null) end = size - 1;
    if (!Number.isSafeInteger(end) || end < start) return { invalid: true };
    end = Math.min(end, size - 1);
  }
  return { start, end, length: end - start + 1 };
}

async function serveRelease(req, res, release) {
  if (!release) {
    if (String(req.headers.accept || '').includes('application/json')) {
      sendJson(res, 404, { code: 'release_not_available', message: '当前构建未配置可下载制品' });
    } else {
      renderErrorPage(res, 404, '当前构建未配置制品', '下载文件不存在或尚未通过完整性校验。请稍后再试，或通过反馈入口告知我们。', { showLogin: false });
    }
    return;
  }
  if (!release.available) {
    throw new HttpError(409, 'release_unavailable', release.reasonText || '该制品当前不可下载');
  }
  const filePath = path.join(config.releasesDir, path.basename(release.fileName));
  let stat;
  try {
    stat = fs.statSync(filePath);
  } catch {
    throw new HttpError(404, 'release_not_available', '下载文件不存在');
  }
  if (!stat.isFile() || stat.size !== release.sizeBytes || (release.mtimeMs && Math.abs(stat.mtimeMs - release.mtimeMs) > 1)) {
    throw new HttpError(409, 'release_unavailable', '制品文件在校验后发生变化，已阻止下载');
  }
  const etag = '"' + release.sha256 + '"';
  if (String(req.headers['if-none-match'] || '') === etag) {
    respond(res, 304, { ETag: etag, 'Cache-Control': 'public, max-age=3600' });
    return;
  }
  const headers = {
    'Content-Type': 'application/octet-stream',
    'Content-Disposition': contentDisposition(release.fileName),
    'Cache-Control': 'public, max-age=3600',
    'ETag': etag,
    'Accept-Ranges': 'bytes',
    'X-Content-Type-Options': 'nosniff'
  };
  const range = parseRangeHeader(req.headers.range, stat.size);
  if (range && range.invalid) {
    respond(res, 416, {
      'Content-Range': 'bytes */' + stat.size,
      'Content-Length': 0,
      'Cache-Control': 'no-store'
    });
    return;
  }
  if (range) {
    headers['Content-Range'] = 'bytes ' + range.start + '-' + range.end + '/' + stat.size;
    headers['Content-Length'] = range.length;
  } else {
    headers['Content-Length'] = stat.size;
  }
  res.statusCode = range ? 206 : 200;
  for (const [name, value] of Object.entries(headers)) res.setHeader(name, value);
  if (req.method === 'HEAD') {
    res.end();
    return;
  }
  await pipelineAsync(fs.createReadStream(filePath, range ? { start: range.start, end: range.end } : undefined), res);
}

function pipelineAsync(source, destination) {
  return new Promise((resolve, reject) => {
    source.on('error', reject);
    destination.on('error', reject);
    destination.on('close', resolve);
    source.pipe(destination);
  });
}

function serveMobile(req, res, pathname) {
  let target;
  try {
    target = resolveMobileRequest(config.mobileDir, pathname);
  } catch (error) {
    if (error instanceof HttpError && error.status === 404) {
      renderErrorPage(res, 404, '移动端应用未配置', 'PWA 静态目录不存在或请求的页面不存在。', { showLogin: false });
      return;
    }
    throw error;
  }
  let stat = null;
  try { stat = fs.statSync(target.filePath); } catch { stat = null; }
  if (!stat || !stat.isFile()) {
    if (isSpaCandidate(pathname)) {
      const indexPath = path.join(config.mobileDir, 'index.html');
      try { stat = fs.statSync(indexPath); } catch { stat = null; }
      if (stat && stat.isFile()) {
        target = { filePath: indexPath, type: 'text/html; charset=utf-8' };
      }
    }
  }
  if (!stat || !stat.isFile()) {
    renderErrorPage(res, 404, '页面不存在', '请求的页面不存在。', { showLogin: false });
    return;
  }
  // /app/ rewrites the PWA's absolute /mobile/ references so one shared shell
  // serves both the desktop local API and the public website correctly.
  const data = adaptMobileAsset(target.relative || path.basename(target.filePath), fs.readFileSync(target.filePath));
  const cacheControl = /\.(html|webmanifest)$/i.test(target.filePath) || /(^|[\\/])sw\.js$/i.test(target.filePath)
    ? 'no-cache'
    : 'public, max-age=300';
  const headers = {
    'Content-Type': target.type || mimeFor(target.filePath),
    'Content-Length': data.length,
    'Cache-Control': cacheControl
  };
  if (/(^|[\\/])sw\.js$/i.test(target.filePath)) headers['Service-Worker-Allowed'] = '/app/';
  respond(res, 200, headers, req.method === 'HEAD' ? undefined : data);
}

// ---------------------------------------------------------------------------
// Login / callback / logout
// ---------------------------------------------------------------------------

function cleanupPendingLogins() {
  const now = Date.now();
  for (const [state, pending] of pendingLogins) {
    if (now - pending.createdAt > config.authFlowTtlMs) { pending.codeVerifier = null; pending.nonce = null; pendingLogins.delete(state); }
  }
  while (pendingLogins.size > MAX_PENDING_LOGINS) {
    const oldest = Array.from(pendingLogins.entries()).sort((a, b) => a[1].createdAt - b[1].createdAt)[0];
    if (!oldest) break;
    pendingLogins.delete(oldest[0]);
  }
}

async function startLogin(req, res, url, mode, requestId) {
  if (!config.hasClientSecret) {
    renderServiceUnavailable(res, '网站服务尚未配置 OIDC client secret。请先运行 scripts/dev/Configure-WebClient.ps1。', requestId);
    return;
  }
  let metadata;
  try {
    metadata = await getMetadata();
  } catch (error) {
    if (error instanceof ServiceUnavailable) {
      renderServiceUnavailable(res, error.message, requestId);
      return;
    }
    throw error;
  }
  cleanupPendingLogins();
  if (pendingLogins.size >= MAX_PENDING_LOGINS) throw new HttpError(429, 'capacity_limit', '登录请求过多，请稍后重试');
  const state = randomToken(32);
  const nonce = randomToken(32);
  const pkce = createPkce();
  const returnTo = isSafeReturnTo(url.searchParams.get('returnTo'));
  pendingLogins.set(state, {
    nonce,
    codeVerifier: pkce.verifier,
    returnTo,
    mode,
    createdAt: Date.now()
  });
  setOauthCookie(res, state);
  const base = mode === 'register'
    ? config.issuer.replace(/\/+$/, '') + '/protocol/openid-connect/registrations'
    : metadata.authorization_endpoint;
  const target = new URL(base);
  target.searchParams.set('client_id', config.clientId);
  target.searchParams.set('redirect_uri', config.redirectUri);
  target.searchParams.set('response_type', 'code');
  target.searchParams.set('scope', config.scopes);
  target.searchParams.set('state', state);
  target.searchParams.set('nonce', nonce);
  target.searchParams.set('code_challenge', pkce.challenge);
  target.searchParams.set('code_challenge_method', 'S256');
  if (url.searchParams.get('prompt') === 'login' || url.searchParams.get('reauth') === '1') {
    target.searchParams.set('max_age', '0');
    target.searchParams.set('prompt', 'login');
  }
  log({ event: 'login_started', mode, return_to: returnTo });
  respond(res, 302, {
    Location: target.toString(),
    'Cache-Control': 'no-store',
    'Referrer-Policy': 'no-referrer'
  });
}

async function handleCallback(req, res, url, requestId) {
  const state = url.searchParams.get('state') || '';
  const cookieState = parseCookies(req.headers.cookie)[config.oauthCookieName] || '';
  const errorCode = url.searchParams.get('error');
  const pending = state ? pendingLogins.get(state) : null;
  try {
    if (errorCode) {
      if (pending) pendingLogins.delete(state);
      clearCookie(res, config.oauthCookieName);
      log({ event: 'login_cancelled', oauth_error: errorCode.slice(0, 64) });
      renderErrorPage(res, 400, '登录未完成', mapOauthError(errorCode), { requestId });
      return;
    }
    if (!state || !pending) {
      clearCookie(res, config.oauthCookieName);
      renderErrorPage(res, 400, '登录状态无效', '登录请求已过期或状态不匹配，请重新登录。', { requestId });
      return;
    }
    if (!timingSafeEqualStrings(state, cookieState)) {
      clearCookie(res, config.oauthCookieName);
      log({ event: 'login_state_cookie_mismatch' });
      renderErrorPage(res, 400, '登录状态无效', '登录请求与当前浏览器不匹配，请重新登录。', { requestId });
      return;
    }
    if (Date.now() - pending.createdAt > config.authFlowTtlMs) {
      pendingLogins.delete(state);
      clearCookie(res, config.oauthCookieName);
      renderErrorPage(res, 400, '登录超时', '登录请求已超时，请重新登录。', { requestId });
      return;
    }
    const code = url.searchParams.get('code');
    if (!code) {
      pendingLogins.delete(state);
      clearCookie(res, config.oauthCookieName);
      renderErrorPage(res, 400, '登录未完成', '身份服务未返回授权码，请重新登录。', { requestId });
      return;
    }
    pendingLogins.delete(state);
    clearCookie(res, config.oauthCookieName);

    const tokens = await exchangeCode(code, pending.codeVerifier);
    const idClaims = await verifyToken(tokens.id_token, { nonce: pending.nonce, kind: 'id' });
    const accessClaims = await verifyToken(tokens.access_token, { nonce: null, kind: 'access' });
    if (idClaims.sub !== accessClaims.sub) {
      throw new HttpError(400, 'oidc_validation_failed', '登录响应校验失败，请重新登录。');
    }
    if (idClaims.email_verified === false) {
      throw new HttpError(403, 'email_not_verified', '邮箱尚未验证，请先完成邮箱验证。');
    }
    const prior = lookupSession(req);
    const priorDeviceKey = prior && prior.session.sid === accessClaims.sid && prior.session.claims.sub === accessClaims.sub ? prior.session.deviceKey : null;
    const sessionId = createSession(tokens, idClaims, accessClaims, priorDeviceKey);
    if(prior) sessions.delete(prior.id);
    setSessionCookie(res, sessionId);
    log({
      event: 'login_completed',
      mode: pending.mode,
      masked_email: maskEmail(idClaims.email || ''),
      email_verified: idClaims.email_verified === true,
      idp_sid_present: typeof idClaims.sid === 'string' && idClaims.sid.length > 0
    });
    respond(res, 303, {
      Location: pending.returnTo || '/account',
      'Cache-Control': 'no-store'
    });
  } catch (error) {
    clearCookie(res, config.oauthCookieName);
    if (error instanceof OidcError) {
      log({ event: 'login_validation_failed', code: error.code });
      renderErrorPage(res, 400, '登录响应校验失败', '身份服务返回的登录响应未通过校验，请重新登录。', { requestId });
      return;
    }
    if (error instanceof HttpError) {
      log({ event: 'login_failed', code: error.code, status: error.status });
      renderErrorPage(res, error.status === 503 ? 503 : 400, '登录未完成', error.message, { requestId });
      return;
    }
    throw error;
  }
}

async function handleLogout(req, res, api, requestId) {
  enforceSameOrigin(req, api ? {} : { allowNullOrigin: true });
  const cookies = parseCookies(req.headers.cookie);
  const sessionId = cookies[config.sessionCookieName];
  const session = sessionId ? sessions.get(sessionId) : null;
  let revocation = { refreshToken: 'no_session', accessToken: 'no_session' };
  if (session) {
    const email = session.claims?.email;
    const tokens = { ...session.tokens };
    try { await cloudRequest({ id: sessionId, session, res }, "POST", "/v1/accounts/me/sessions/current", {}); } catch { /* local logout always completes */ }
    sessions.delete(sessionId);
    revocation = {
      refreshToken: await revokeToken(tokens.refresh_token, 'refresh_token'),
      accessToken: await revokeToken(tokens.access_token, 'access_token')
    };
    log({
      event: 'logout',
      masked_email: maskEmail(email),
      refresh_revocation: revocation.refreshToken,
      access_revocation: revocation.accessToken
    });
  } else {
    log({ event: 'logout_no_session' });
  }
  clearCookie(res, config.sessionCookieName);
  clearCookie(res, config.oauthCookieName);
  // Return to the account page so the browser naturally renders the logged-out state.
  // The BFF does not put id_token_hint in a URL and does not terminate the IdP-wide SSO
  // session on its own; see README limitations.
  if (req.url?.includes('sso=1')) {
    const metadata = await getMetadata();
    const target = escapeHtml(metadata.end_session_endpoint);
    const html = '<!doctype html><meta charset="utf-8"><title>SSO sign out</title><form method="post" action="' + target + '">' +
      '<input type="hidden" name="client_id" value="' + escapeHtml(config.clientId) + '">' +
      '<input type="hidden" name="post_logout_redirect_uri" value="' + escapeHtml(config.postLogoutRedirectUri) + '">' +
      '<button type="submit">继续退出浏览器 SSO / Continue SSO sign out</button></form>';
    respond(res, 200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store',
      'Content-Security-Policy': "default-src 'none'; form-action " + new URL(metadata.end_session_endpoint).origin }, html);
    return;
  }
  const redirectTo = '/account?loggedOut=1';
  if (api) {
    sendJson(res, 200, {
      ok: true,
      redirectTo,
      revocation: {
        refreshToken: revocation.refreshToken,
        accessToken: revocation.accessToken
      }
    });
  } else {
    respond(res, 303, { Location: redirectTo, 'Cache-Control': 'no-store' });
  }
}

function renderLogoutPage(res) {
  const html = '<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">' +
    '<title>退出登录 — FitnessAnalyzer</title><style>' +
    ':root{--bg:#101413;--surface:#171d1b;--ink:#f0f5f0;--muted:#a3b2a9;--line:#303d36;--accent:#b9f76b;--accentink:#17220c;color-scheme:dark}' +
    'html[data-theme=light]{--bg:#f4f6f0;--surface:#fff;--ink:#19251c;--muted:#536458;--line:#d5dfd3;--accent:#427d19;--accentink:#fff;color-scheme:light}' +
    '*{box-sizing:border-box}body{margin:0;min-height:100vh;display:grid;place-items:center;background:var(--bg);color:var(--ink);font-family:Inter,"Segoe UI","Microsoft YaHei",sans-serif;padding:24px}' +
    '.card{width:min(480px,100%);background:var(--surface);border:1px solid var(--line);border-radius:16px;padding:32px}' +
    'h1{font-size:24px;margin:0 0 8px}p{color:var(--muted)}.actions{display:flex;gap:10px;margin-top:22px}' +
    'button,a.btn{display:inline-flex;align-items:center;justify-content:center;border:1px solid var(--line);background:var(--surface);color:var(--ink);border-radius:9px;padding:11px 18px;font:inherit;font-weight:650;text-decoration:none;cursor:pointer}' +
    'button.primary{background:var(--accent);color:var(--accentink);border-color:transparent}</style></head><body><main class="card">' +
    '<h1>退出登录</h1><p>退出后会撤销当前网站会话并清除登录 Cookie。</p>' +
    '<form method="post" action="/logout"><div class="actions"><button class="primary" type="submit">退出登录</button><a class="btn" href="/account">返回账号中心</a></div></form>' +
    '</main></body></html>';
  sendHtml(res, 200, html);
}

// ---------------------------------------------------------------------------
// API routes
// ---------------------------------------------------------------------------

function normalizeDevice(raw, workspaceId) {
  if (!raw || typeof raw !== 'object') return null;
  return {
    id: raw.deviceId || raw.id || null,
    workspaceId: raw.workspaceId || workspaceId || null,
    deviceKey: raw.deviceKey || null,
    sessionId: raw.sessionId || null,
    name: raw.name || null,
    platform: raw.platform || null,
    state: raw.state || null,
    createdAt: raw.createdAt || null,
    revokedAt: raw.revokedAt || null,
    deviceCreated: raw.deviceCreated === true,
    sessionCreated: raw.sessionCreated === true,
    deviceReactivated: raw.deviceReactivated === true
  };
}

function validateProfilePatch(body) {
  const patch = {};
  for (const [field, maxLength] of Object.entries(PROFILE_FIELDS)) {
    if (body[field] === undefined) continue;
    if (typeof body[field] !== 'string') {
      throw new HttpError(400, 'validation_error', field + ' 必须是字符串');
    }
    const value = body[field].trim();
    if (!value || value.length > maxLength) {
      throw new HttpError(400, 'validation_error', field + ' 长度必须为 1-' + maxLength);
    }
    patch[field] = value;
  }
  if (Object.keys(patch).length === 0) {
    throw new HttpError(400, 'validation_error', '至少需要提供一个可修改的资料字段');
  }
  return patch;
}

async function resolveWorkspaceId(ctx, candidate) {
  let workspaceId = typeof candidate === 'string' ? candidate.trim() : '';
  if (workspaceId) {
    if (!isUuid(workspaceId)) throw new HttpError(400, 'validation_error', 'workspaceId 必须是 UUID');
    return workspaceId;
  }
  const result = await cloudRequest(ctx, 'GET', '/v1/workspaces');
  const workspaces = Array.isArray(result.data) ? result.data : [];
  if (workspaces.length === 0) return null;
  if (workspaces.length > 1) {
    throw new HttpError(400, 'workspace_required', '当前账号有多个工作区，请先指定 workspaceId');
  }
  return workspaces[0].id;
}

async function handleApi(req, res, url, requestId) {
  const method = req.method || 'GET';
  enforceSameOrigin(req);
  const found = requireSession(req, res);
  const ctx = { id: found.id, session: found.session, res };

  if (url.pathname === '/api/account/export' && method === 'GET') {
    const result = await cloudRequest(ctx, 'GET', '/v1/accounts/me/export');
    sendJson(res, 200, result.data, { 'Content-Disposition': 'attachment; filename=fitnessanalyzer-account.json' }); return;
  }
  if (url.pathname === '/api/account/deletion' && method === 'POST') {
    const body = await readJsonBody(req);
    const result = await cloudRequest(ctx, 'POST', '/v1/accounts/me/deletion', { confirmation: body.confirmation });
    sessions.delete(ctx.id); clearCookie(res, config.sessionCookieName);
    sendJson(res, 202, result.data); return;
  }
  if (url.pathname === '/api/logout-all' && method === 'POST') {
    const result = await cloudRequest(ctx, 'POST', '/v1/accounts/me/sessions/logout-all', {});
    sessions.delete(ctx.id); clearCookie(res, config.sessionCookieName);
    sendJson(res, 202, result.data); return;
  }
  if (url.pathname === '/api/me') {
    if (method === 'GET') {
      const result = await cloudRequest(ctx, 'GET', '/v1/accounts/me');
      sendJson(res, 200, { account: result.data });
      return;
    }
    if (method === 'PATCH') {
      const body = await readJsonBody(req);
      const patch = validateProfilePatch(body);
      const result = await cloudRequest(ctx, 'PATCH', '/v1/accounts/me', patch);
      sendJson(res, 200, { account: result.data });
      return;
    }
    throw new HttpError(405, 'method_not_allowed', '方法不被支持');
  }

  if (url.pathname === '/api/workspaces') {
    if (method === 'GET') {
      const result = await cloudRequest(ctx, 'GET', '/v1/workspaces');
      sendJson(res, 200, { workspaces: Array.isArray(result.data) ? result.data : [] });
      return;
    }
    if (method === 'POST') {
      const body = await readJsonBody(req);
      const clientWorkspaceId = typeof body.clientWorkspaceId === 'string' ? body.clientWorkspaceId.trim() : '';
      const displayName = typeof body.displayName === 'string' ? body.displayName.trim() : '';
      const schemaVersion = body.schemaVersion === undefined ? 20 : Number(body.schemaVersion);
      if (!/^[A-Za-z0-9][A-Za-z0-9._:-]{2,199}$/.test(clientWorkspaceId)) {
        throw new HttpError(400, 'validation_error', 'clientWorkspaceId 必须为 3-200 位字母/数字/._:-，且以字母或数字开头');
      }
      if (!displayName || displayName.length > 200) {
        throw new HttpError(400, 'validation_error', 'displayName 长度必须为 1-200');
      }
      if (!Number.isInteger(schemaVersion) || schemaVersion < 1 || schemaVersion > 10000) {
        throw new HttpError(400, 'validation_error', 'schemaVersion 必须是 1-10000 的整数');
      }
      const result = await cloudRequest(ctx, 'POST', '/v1/workspaces', {
        clientWorkspaceId,
        displayName,
        schemaVersion
      });
      sendJson(res, result.status === 201 ? 201 : 200, {
        workspace: result.data,
        created: result.status === 201
      });
      return;
    }
    throw new HttpError(405, 'method_not_allowed', '方法不被支持');
  }

  const unbindMatch = /^\/api\/workspaces\/([^/]+)\/binding$/.exec(url.pathname);
  if (unbindMatch) {
    if (method !== 'DELETE') throw new HttpError(405, 'method_not_allowed', '方法不被支持');
    if (!isUuid(unbindMatch[1])) throw new HttpError(400, 'validation_error', 'workspaceId 必须是 UUID');
    await cloudRequest(ctx, 'DELETE', '/v1/workspaces/' + encodeURIComponent(unbindMatch[1]) + '/binding');
    respond(res, 204, { 'Cache-Control': 'no-store' });
    return;
  }

  if (url.pathname === '/api/devices') {
    if (method === 'GET') {
      const workspaceId = await resolveWorkspaceId(ctx, url.searchParams.get('workspaceId'));
      if (!workspaceId) {
        sendJson(res, 200, { workspaceId: null, devices: [], deviceActive: false, requiresDeviceRegistration: false });
        return;
      }
      try {
        const result = await cloudRequest(ctx, 'GET', '/v1/workspaces/' + encodeURIComponent(workspaceId) + '/devices');
        sendJson(res, 200, { workspaceId, devices: Array.isArray(result.data) ? result.data : [], deviceActive: true, requiresDeviceRegistration: false });
      } catch (error) {
        // Cloud Server 3.4-C (device sessions) guards workspace device listing with an
        // active device session (X-Device-Key). A browser that has not registered itself
        // yet receives 403 device_not_active; this is a normal UI state, not a failure.
        if (error instanceof HttpError && error.status === 403 && (error.code === 'device_not_active' || error.code === 'forbidden')) {
          sendJson(res, 200, { workspaceId, devices: [], deviceActive: false, requiresDeviceRegistration: true });
          return;
        }
        throw error;
      }
      return;
    }
    if (method === 'POST') {
      const body = await readJsonBody(req);
      const workspaceId = await resolveWorkspaceId(ctx, body.workspaceId);
      if (!workspaceId) throw new HttpError(400, 'workspace_required', '当前账号还没有绑定工作区，请先绑定工作区');
      const name = typeof body.name === 'string' ? body.name.trim() : '';
      const platform = typeof body.platform === 'string' ? body.platform.trim().toUpperCase() : '';
      const deviceKey = ctx.session.deviceKey;
      if (!name || name.length > 120) {
        throw new HttpError(400, 'validation_error', '设备名称长度必须为 1-120');
      }
      if (!['WINDOWS', 'MACOS', 'LINUX', 'ANDROID', 'IOS', 'BROWSER', 'OTHER'].includes(platform)) {
        throw new HttpError(400, 'validation_error', 'platform 必须是 WINDOWS/MACOS/LINUX/ANDROID/IOS/BROWSER/OTHER');
      }
      const result = await cloudRequest(ctx, 'POST', '/v1/workspaces/' + encodeURIComponent(workspaceId) + '/devices', {
        deviceKey,
        name,
        platform
      });
      sendJson(res, result.status === 201 ? 201 : 200, {
        workspaceId,
        device: normalizeDevice(result.data, workspaceId),
        registration: result.data
      });
      return;
    }
    throw new HttpError(405, 'method_not_allowed', '方法不被支持');
  }

  const deviceMatch = /^\/api\/devices\/([^/]+)\/([^/]+)$/.exec(url.pathname);
  if (deviceMatch) {
    if (method !== 'DELETE') throw new HttpError(405, 'method_not_allowed', '方法不被支持');
    const workspaceId = deviceMatch[1];
    const deviceId = deviceMatch[2];
    if (!isUuid(workspaceId) || !isUuid(deviceId)) {
      throw new HttpError(400, 'validation_error', 'workspaceId 和 deviceId 必须是 UUID');
    }
    await cloudRequest(ctx, 'DELETE', '/v1/workspaces/' + encodeURIComponent(workspaceId) + '/devices/' + encodeURIComponent(deviceId));
    respond(res, 204, { 'Cache-Control': 'no-store' });
    return;
  }

  throw new HttpError(404, 'not_found', '接口不存在');
}

async function handleSessionInfo(req, res) {
  const found = lookupSession(req);
  if (!found) {
    sendJson(res, 200, { authenticated: false });
    return;
  }
  const session = found.session;
  sendJson(res, 200, {
    authenticated: true,
    account: {
      email: session.claims.email,
      name: session.claims.name,
      preferredUsername: session.claims.preferred_username
    },
    expiresAt: new Date(session.tokens.expires_at).toISOString(),
    sessionExpiresAt: new Date(session.expiresAt).toISOString(),
    cookieSecure: config.cookieSecure
  });
}


// ---------------------------------------------------------------------------
// Releases, download, feedback, PWA and sync proxy
// ---------------------------------------------------------------------------

function clientAddress(req) {
  let address = String(req.socket && req.socket.remoteAddress ? req.socket.remoteAddress : 'unknown');
  if (config.trustProxy) {
    const forwarded = String(req.headers['x-forwarded-for'] || '').split(',')[0].trim();
    if (forwarded) address = forwarded;
  }
  return address.replace(/^::ffff:/i, '') || 'unknown';
}

async function handleReleasesApi(req, res) {
  const catalog = await getReleases(config);
  sendJson(res, 200, catalog, { 'Cache-Control': 'public, max-age=30' });
}

async function handleDownload(req, res, releaseId) {
  let release = null;
  if (releaseId === null) {
    release = await findLatestRelease(config);
    if (!release) {
      const catalog = await getReleases(config);
      if (String(req.headers.accept || '').includes('application/json')) {
        sendJson(res, 404, { code: 'release_not_configured', message: catalog.message || '当前构建未配置可下载制品', status: catalog.status });
      } else {
        renderErrorPage(res, 404, '当前构建未配置制品', '下载文件不存在或尚未通过完整性校验。请稍后再试，或通过反馈入口告知我们。', { showLogin: false });
      }
      return;
    }
  } else {
    release = await findRelease(config, releaseId);
  }
  await serveRelease(req, res, release);
}

function feedbackResponse(res, record, options = {}) {
  setImmediate(() => {
    notifyFeedback(config.smtp, record)
      .then((result) => log({ event: 'feedback_notification', feedback_id: record.id, status: result.status, code: result.code || null }))
      .catch(() => log({ event: 'feedback_notification', feedback_id: record.id, status: 'failed' }));
  });
  if (options.form) {
    respond(res, 303, { Location: '/feedback/thanks', 'Cache-Control': 'no-store' });
    return;
  }
  sendJson(res, 201, {
    ok: true,
    id: record.id,
    receivedAt: record.receivedAt,
    emailNotification: config.hasSmtp ? 'queued' : 'disabled'
  });
}

async function handleFeedback(req, res, options = {}) {
  if (!config.feedback.enabled) throw new HttpError(404, 'feedback_disabled', '反馈入口当前未开放');
  enforceSameOrigin(req);
  const ip = clientAddress(req);
  const key = clientKey(ip, feedbackSalt);
  const limit = feedbackLimiter.take(key);
  if (!limit.allowed) {
    res.setHeader('Retry-After', String(limit.retryAfterSeconds));
    throw new HttpError(429, 'rate_limited', '反馈提交过于频繁，请稍后再试', { retryAfterSeconds: limit.retryAfterSeconds });
  }
  const raw = options.form
    ? await readUrlEncodedBody(req, { limit: config.feedback.maxBytes })
    : await readJsonBody(req, { limit: config.feedback.maxBytes });
  const fields = validateFeedbackBody(raw);
  const record = buildFeedbackRecord(fields, {
    ipHash: key,
    userAgent: req.headers['user-agent'] || ''
  });
  try {
    await appendFeedback(config.feedback.file, record);
  } catch (error) {
    log({ event: 'feedback_storage_failed', message: error && error.message ? String(error.message).slice(0, 160) : 'unknown' });
    throw new HttpError(503, 'feedback_storage_failed', '反馈暂时无法保存，请稍后重试或通过邮件联系');
  }
  log({ event: 'feedback_received', feedback_id: record.id, category: record.category, contact: record.contactAllowed });
  feedbackResponse(res, record, { form: options.form });
}

async function handleSyncApi(req, res, url, requestId) {
  // Authenticate before route parsing so unauthenticated callers cannot probe
  // which sync sub-routes or UUID shapes exist.
  const found = requireSession(req, res);
  const route = matchSyncRoute(req.method || 'GET', url.pathname, url.searchParams);
  if (!route) throw new HttpError(404, 'not_found', '接口不存在');
  if (route.method === 'POST') enforceSameOrigin(req);
  const ctx = { id: found.id, session: found.session, res };
  const deviceKey = resolveDeviceKey(req.headers['x-device-key'], found.session.deviceKey);
  const syncCloud = (method, requestPath, body, options) => cloudRequest(ctx, method, requestPath, body, Object.assign({
    deviceKey,
    timeoutMs: config.syncTimeoutMs
  }, options || {}));
  try {
    if (route.kind === 'workspaces') {
      const result = await syncCloud('GET', '/v1/workspaces');
      sendJson(res, 200, { workspaces: sanitizeWorkspaces(result.data) });
      return;
    }
    await assertWorkspaceMember((method, requestPath) => syncCloud(method, requestPath), route.workspaceId);
    if (route.kind === 'push') {
      const { text, total } = await readRawBody(req, { limit: SYNC_PUSH_MAX_BYTES, contentType: 'application/json' });
      if (total === 0) throw new HttpError(400, 'invalid_request', '请求体不能为空');
      let parsed;
      try { parsed = JSON.parse(text); } catch { throw new HttpError(400, 'invalid_request', '请求体不是有效 JSON'); }
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) throw new HttpError(400, 'invalid_request', '请求体必须是 JSON 对象');
      const result = await syncCloud('POST', route.upstreamPath + route.upstreamQuery, undefined, { rawBody: text });
      sendJson(res, result.status, result.data);
      return;
    }
    if (route.kind === 'ack') {
      const body = await readJsonBody(req, { limit: 8 * 1024 });
      const result = await syncCloud('POST', route.upstreamPath + route.upstreamQuery, body);
      sendJson(res, result.status, result.data);
      return;
    }
    const result = await syncCloud('GET', route.upstreamPath + route.upstreamQuery);
    sendJson(res, result.status, result.data);
  } catch (error) {
    const mapped = mapUpstreamError(error);
    if (mapped instanceof HttpError && mapped.status === 429 && mapped.details && mapped.details.retryAfterSeconds) {
      res.setHeader('Retry-After', String(mapped.details.retryAfterSeconds));
    }
    if (mapped instanceof HttpError && (mapped.status === 401 || mapped.status === 403)) {
      log({ event: 'sync_proxy_denied', status: mapped.status, code: mapped.code, route: route.kind });
    }
    throw mapped;
  }
}

function dataDirectoryWritable() {
  try {
    fs.mkdirSync(config.dataDir, { recursive: true, mode: 0o700 });
    fs.accessSync(config.dataDir, fs.constants.W_OK);
    return true;
  } catch {
    return false;
  }
}

async function readinessPayload() {
  const checks = {
    website: fs.existsSync(path.join(config.websiteDir, 'FA-website.html')),
    dataDirectory: dataDirectoryWritable(),
    releasesDirectory: fs.existsSync(config.releasesDir),
    mobileDirectory: fs.existsSync(path.join(config.mobileDir, 'index.html')),
    oidcConfigured: config.hasClientSecret,
    feedbackEnabled: config.feedback.enabled,
    smtpConfigured: config.hasSmtp
  };
  const ready = checks.website && checks.dataDirectory;
  return {
    status: ready ? 'UP' : 'DOWN',
    service: 'website-bff',
    version: SERVICE_VERSION,
    time: new Date().toISOString(),
    uptimeSeconds: Math.floor((Date.now() - startedAt) / 1000),
    checks
  };
}

async function handleReady(res) {
  const payload = await readinessPayload();
  sendJson(res, payload.status === 'UP' ? 200 : 503, payload, { 'Cache-Control': 'no-store' });
}

// ---------------------------------------------------------------------------
// Request router
// ---------------------------------------------------------------------------

async function route(req, res, requestId) {
  const method = req.method || 'GET';
  const url = new URL(req.url || '/', config.origin);
  const pathname = url.pathname;
  if (pathname === '/api/account/export' || pathname === '/api/account/deletion' || pathname === '/api/logout-all') {
    await handleApi(req,res,url,requestId); return;
  }
  if (/^\/account-deletions\/[0-9a-f-]{36}$/.test(pathname) && method === 'GET') {
    const response = await fetch(config.cloudApiBase + pathname, { signal: AbortSignal.timeout(5000) });
    const data = await response.json(); sendJson(res,response.status,data); return;
  }

  if (method === 'GET' || method === 'HEAD') {
    const staticEntry = resolveStaticEntry(pathname);
    if (staticEntry) {
      serveStatic(req, res, staticEntry);
      return;
    }
    if (pathname === '/healthz') {
      const ready = await readinessPayload();
      sendJson(res, 200, {
        status: 'UP',
        service: 'website-bff',
        version: SERVICE_VERSION,
        configured: config.hasClientSecret,
        oidc: {
          issuer: config.issuer,
          discovered: metadataCache !== null
        },
        cloud: { base: config.cloudApiBase },
        sessionStore: 'memory',
        sessionCount: sessions.size,
        uptimeSeconds: Math.floor((Date.now() - startedAt) / 1000),
        ready: ready.status,
        checks: ready.checks
      });
      return;
    }
    if (pathname === '/health') {
      sendJson(res, 200, {
        status: 'UP',
        service: 'website-bff',
        version: SERVICE_VERSION,
        time: new Date().toISOString(),
        uptimeSeconds: Math.floor((Date.now() - startedAt) / 1000)
      });
      return;
    }
    if (pathname === '/ready') {
      await handleReady(res);
      return;
    }
    if (pathname === '/api/releases') {
      await handleReleasesApi(req, res);
      return;
    }
    if (pathname === '/download/latest') {
      await handleDownload(req, res, null);
      return;
    }
    const downloadMatch = /^\/download\/([A-Za-z0-9._-]{1,120})$/.exec(pathname);
    if (downloadMatch) {
      await handleDownload(req, res, downloadMatch[1]);
      return;
    }
    if (pathname === '/app' || pathname.startsWith('/app/')) {
      serveMobile(req, res, pathname);
      return;
    }
    if (pathname.startsWith('/api/sync/')) {
      await handleSyncApi(req, res, url, requestId);
      return;
    }
    if (pathname === '/login') {
      await startLogin(req, res, url, 'login', requestId);
      return;
    }
    if (pathname === '/register') {
      await startLogin(req, res, url, 'register', requestId);
      return;
    }
    if (pathname === '/auth/callback') {
      await handleCallback(req, res, url, requestId);
      return;
    }
    if (pathname === '/logout') {
      renderLogoutPage(res);
      return;
    }
    if (pathname === '/api/session') {
      await handleSessionInfo(req, res);
      return;
    }
    if (pathname === '/api/me' || pathname === '/api/workspaces' || pathname === '/api/devices') {
      await handleApi(req, res, url, requestId);
      return;
    }
    if (/^\/api\/devices\/[^/]+\/[^/]+$/.test(pathname)) {
      await handleApi(req, res, url, requestId);
      return;
    }
    if (/^\/api\/workspaces\/[^/]+\/binding$/.test(pathname)) {
      await handleApi(req, res, url, requestId);
      return;
    }
    if (pathname === '/favicon.ico') {
      respond(res, 204, {});
      return;
    }
  }

  if (method === 'POST') {
    if (pathname === '/logout') {
      await handleLogout(req, res, false, requestId);
      return;
    }
    if (pathname === '/api/logout') {
      await handleLogout(req, res, true, requestId);
      return;
    }
    if (pathname === '/api/feedback') {
      await handleFeedback(req, res, { form: false });
      return;
    }
    if (pathname === '/feedback') {
      await handleFeedback(req, res, { form: true });
      return;
    }
    if (pathname.startsWith('/api/sync/')) {
      await handleSyncApi(req, res, url, requestId);
      return;
    }
    if (pathname === '/api/me' || pathname === '/api/workspaces' || pathname === '/api/devices') {
      await handleApi(req, res, url, requestId);
      return;
    }
  }

  if (method === 'PATCH' && pathname === '/api/me') {
    await handleApi(req, res, url, requestId);
    return;
  }

  if (method === 'DELETE' && (/^\/api\/devices\/[^/]+\/[^/]+$/.test(pathname) || /^\/api\/workspaces\/[^/]+\/binding$/.test(pathname))) {
    await handleApi(req, res, url, requestId);
    return;
  }

  if (method === 'GET' && pathname === '/assets/') {
    respond(res, 404, { 'Content-Type': 'text/plain; charset=utf-8' }, 'Not found');
    return;
  }

  if (pathname.startsWith('/api/')) {
    throw new HttpError(404, 'not_found', '接口不存在');
  }
  renderErrorPage(res, 404, '页面不存在', '请求的页面不存在。', { requestId, showLogin: false });
}

// ---------------------------------------------------------------------------
// Server lifecycle
// ---------------------------------------------------------------------------

const requestHandler = (req, res) => {
  const requestId = crypto.randomUUID();
  const started = Date.now();
  securityHeaders(res);
  applyTransportHeaders(req, res);
  res.setHeader('X-Request-Id', requestId);
  let pathname = '/';
  try {
    pathname = new URL(req.url || '/', config.origin).pathname;
  } catch {
    pathname = '/';
  }
  route(req, res, requestId)
    .catch((error) => {
      if (res.headersSent) {
        try { res.end(); } catch { /* already closed */ }
        return;
      }
      if (error instanceof HttpError) {
        if (error.status === 429 && error.details && error.details.retryAfterSeconds && !res.headersSent) {
          res.setHeader('Retry-After', String(error.details.retryAfterSeconds));
        }
        if (pathname.startsWith('/api/') || String(req.headers.accept || '').includes('application/json')) {
          sendJson(res, error.status, Object.assign({
            code: error.code,
            message: error.message,
            requestId
          }, error.details ? { details: error.details } : {}));
        } else if (error.status === 503) {
          renderServiceUnavailable(res, error.message, requestId);
        } else {
          renderErrorPage(res, error.status, '请求未完成', error.message, { requestId });
        }
      } else {
        log({
          event: 'unhandled_error',
          name: error && error.name ? error.name : 'Error',
          message: error && error.message ? String(error.message).slice(0, 200) : 'unknown'
        });
        if (pathname.startsWith('/api/') || String(req.headers.accept || '').includes('application/json')) {
          sendJson(res, 500, { code: 'internal_error', message: '服务器内部错误', requestId });
        } else {
          renderErrorPage(res, 500, '服务器错误', '服务器暂时无法完成请求，请稍后重试。', { requestId });
        }
      }
    })
    .finally(() => {
      log({
        event: 'http_request',
        method: req.method,
        path: pathname,
        status: res.statusCode,
        duration_ms: Date.now() - started
      });
    });
};
const server = config.tlsCertFile ? https.createServer({ cert: fs.readFileSync(config.tlsCertFile), key: fs.readFileSync(config.tlsKeyFile) }, requestHandler) : http.createServer(requestHandler);



server.requestTimeout = 30000;
server.headersTimeout = 15000;
server.keepAliveTimeout = 5000;

server.on('error', (error) => {
  if (error && error.code === 'EADDRINUSE') {
    console.error('[website-bff] port ' + config.port + ' is already in use on ' + config.bind);
  } else {
    console.error('[website-bff] server error: ' + (error && error.message ? error.message : String(error)));
  }
  process.exit(1);
});

server.listen(config.port, config.bind, () => {
  log({
    event: 'server_started',
    bind: config.bind,
    port: config.port,
    origin: config.origin,
    issuer: config.issuer,
    client_id: config.clientId,
    client_secret_configured: config.hasClientSecret,
    cookie_secure: config.cookieSecure,
    cloud_api: config.cloudApiBase
  });
  if (!config.hasClientSecret) {
    console.warn('[website-bff] client secret is missing; run scripts/dev/Configure-WebClient.ps1 before signing in');
  }
  if (!config.cookieSecure) {
    console.warn('[website-bff] local HTTP mode: session cookie is HttpOnly + SameSite=Lax but not Secure; set FA_WEB_COOKIE_SECURE=1 behind HTTPS');
  }
});

const cleanupTimer = setInterval(() => {
  const now = Date.now();
  for (const [id, session] of sessions) {
    if (now > session.expiresAt) sessions.delete(id);
  }
  cleanupPendingLogins();
}, 60 * 1000);
cleanupTimer.unref();

function shutdown(signal) {
  sessions.clear();
  for (const pending of pendingLogins.values()) { pending.codeVerifier = null; pending.nonce = null; }
  pendingLogins.clear();
  log({ event: 'server_stopping', signal });
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 5000).unref();
}
process.on('SIGINT', () => shutdown('SIGINT'));
process.on('SIGTERM', () => shutdown('SIGTERM'));
