#!/usr/bin/env node
/**
 * Real local end-to-end test for the website BFF (3.4-C D).
 *
 * Exercises: registration -> MailHog email verification -> login -> account profile ->
 * workspace binding -> device register/list/revoke -> logout -> session replay rejection,
 * using the real local Keycloak (8180), MailHog (8025), PostgreSQL (55432) and Cloud Server
 * (8081). It never prints tokens, authorization codes, passwords or verification links.
 *
 * Prerequisites:
 *   - scripts/dev/Configure-WebClient.ps1 has been run (writes .local-cloud/website-server.env)
 *   - website-server/run.ps1 is running on 127.0.0.1:8090
 *   - local Keycloak / MailHog / Cloud Server are up
 *
 * Usage: node e2e/website-account-e2e.mjs
 */
import fs from 'node:fs';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const SERVER_DIR = path.dirname(__dirname);
const REPO_ROOT = path.dirname(SERVER_DIR);
const BFF_BASE = (process.env.FA_WEB_BASE || 'http://127.0.0.1:8090').replace(/\/+$/, '');
const KEYCLOAK_BASE = (process.env.FA_KEYCLOAK_BASE || 'http://127.0.0.1:8180').replace(/\/+$/, '');
const REALM = process.env.FA_REALM || 'fitnessanalyzer';
const MAILHOG_BASE = (process.env.FA_MAILHOG_URL || 'http://127.0.0.1:8025').replace(/\/+$/, '');
const CLOUD_BASE = (process.env.FA_WEB_CLOUD_API_BASE || 'http://127.0.0.1:8081').replace(/\/+$/, '');
const DEBUG = process.env.FA_E2E_DEBUG === '1';
const EVIDENCE_DIR = path.join(SERVER_DIR, 'evidence');
const SECRET_FILE = path.join(REPO_ROOT, '.local-cloud', 'website-server.env');
const STAMP = Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 7);
const EMAIL = 'fa.web.e2e.' + STAMP + '@fitnessanalyzer.example';
const PASSWORD = 'FaWeb!' + STAMP + 'A9';
const CLIENT_WORKSPACE_ID = 'web-e2e-' + STAMP;
const MASKED_EMAIL = EMAIL.replace(/^(fa\.web\.e2e\.[^.@]+).*?(@.*)$/, '$1***$2');

const results = [];
const startedAt = new Date();
const evidenceLines = [];

function record(line) {
  evidenceLines.push(line);
  console.log(line);
}

function check(name, ok, detail) {
  results.push({ name, ok, detail: detail || '' });
  record((ok ? 'PASS ' : 'FAIL ') + name + (detail ? ' :: ' + detail : ''));
}

function debug(message) {
  if (DEBUG) console.error('[e2e] ' + message);
}

function safeUrl(value) {
  try {
    const url = new URL(value);
    return url.origin + url.pathname;
  } catch {
    return '(invalid-url)';
  }
}

function htmlDecode(value) {
  return String(value)
    .replace(/&amp;/g, '&')
    .replace(/&quot;/g, '"')
    .replace(/&#x2F;/gi, '/')
    .replace(/&#47;/g, '/')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&nbsp;/g, ' ');
}

function decodeQuotedPrintable(text) {
  const withoutSoftBreaks = String(text || '').replace(/=\r?\n/g, '');
  let out = '';
  for (let i = 0; i < withoutSoftBreaks.length; i += 1) {
    const ch = withoutSoftBreaks[i];
    if (ch === '=' && i + 2 < withoutSoftBreaks.length &&
        /^[0-9A-Fa-f]{2}$/.test(withoutSoftBreaks.slice(i + 1, i + 3))) {
      out += String.fromCharCode(parseInt(withoutSoftBreaks.slice(i + 1, i + 3), 16));
      i += 2;
    } else {
      out += ch;
    }
  }
  return out;
}

class CookieJar {
  constructor() {
    this.cookies = new Map();
  }

  header() {
    return Array.from(this.cookies.entries()).map(([name, item]) => name + '=' + item.value).join('; ');
  }

  capture(setCookies) {
    for (const raw of setCookies || []) {
      const pair = String(raw).split(';', 1)[0];
      const index = pair.indexOf('=');
      if (index <= 0) continue;
      const name = pair.slice(0, index).trim();
      const value = pair.slice(index + 1).trim();
      const lower = String(raw).toLowerCase();
      const expired = lower.includes('max-age=0') || lower.includes('expires=thu, 01 jan 1970');
      if (expired) {
        this.cookies.delete(name);
      } else {
        this.cookies.set(name, { value, raw: String(raw) });
      }
    }
  }

  get(name) {
    return this.cookies.get(name) || null;
  }

  delete(name) {
    this.cookies.delete(name);
  }
}

let jar = new CookieJar();

function setJar(next) {
  jar = next;
}

async function http(method, url, options = {}) {
  const localJar = options.jar || jar;
  let currentUrl = url;
  let currentMethod = method;
  let body = undefined;
  let extraHeaders = Object.assign({ Accept: 'text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8' }, options.headers || {});
  if (options.form) {
    body = new URLSearchParams(options.form).toString();
    extraHeaders['Content-Type'] = 'application/x-www-form-urlencoded';
  } else if (options.json) {
    body = JSON.stringify(options.json);
    extraHeaders['Content-Type'] = 'application/json';
  } else if (typeof options.rawBody === 'string') {
    body = options.rawBody;
  }
  const follow = options.followRedirects !== false;
  for (let redirects = 0; redirects < 12; redirects += 1) {
    const headers = Object.assign({}, extraHeaders);
    const cookieHeader = localJar.header();
    if (cookieHeader) headers.Cookie = cookieHeader;
    let response;
    try {
      response = await fetch(currentUrl, {
        method: currentMethod,
        headers,
        body: currentMethod === 'GET' || currentMethod === 'HEAD' ? undefined : body,
        redirect: 'manual',
        signal: AbortSignal.timeout(20000)
      });
    } catch (error) {
      throw new Error('HTTP request failed for ' + safeUrl(currentUrl) + ': ' + (error && error.name ? error.name : 'error'));
    }
    const setCookies = typeof response.headers.getSetCookie === 'function'
      ? response.headers.getSetCookie()
      : [];
    localJar.capture(setCookies);
    if (response.status >= 300 && response.status < 400 && follow) {
      const location = response.headers.get('location');
      if (!location) {
        return { status: response.status, headers: response.headers, body: await response.text(), url: currentUrl, setCookies };
      }
      const next = new URL(location, currentUrl).toString();
      debug('redirect ' + response.status + ' ' + safeUrl(currentUrl) + ' -> ' + safeUrl(next));
      if (response.status === 303 || (response.status === 302 && currentMethod === 'POST') || (response.status === 301 && currentMethod === 'POST')) {
        currentMethod = 'GET';
        body = undefined;
        delete extraHeaders['Content-Type'];
      }
      currentUrl = next;
      continue;
    }
    const text = await response.text();
    return { status: response.status, headers: response.headers, body: text, url: currentUrl, setCookies };
  }
  throw new Error('Too many redirects from ' + safeUrl(url));
}

function attr(tag, name) {
  const pattern = new RegExp('\\b' + name + '\\s*=\\s*("([^"]*)"|\'([^\']*)\')', 'i');
  const match = pattern.exec(tag);
  return match ? (match[2] !== undefined ? match[2] : match[3]) : null;
}

function formAction(html, formId) {
  const forms = html.match(/<form\b[^>]*>/gi) || [];
  for (const tag of forms) {
    if (tag.toLowerCase().includes(formId.toLowerCase())) return attr(tag, 'action');
  }
  return null;
}

function hiddenInputs(html, formId) {
  const start = html.indexOf(formId);
  if (start < 0) return {};
  const formStart = html.lastIndexOf('<form', start);
  const formEnd = html.indexOf('</form>', start);
  const block = formStart >= 0 && formEnd > formStart ? html.slice(formStart, formEnd) : html;
  const values = {};
  const inputs = block.match(/<input\b[^>]*>/gi) || [];
  for (const tag of inputs) {
    const name = attr(tag, 'name');
    const type = attr(tag, 'type');
    if (name && String(type || '').toLowerCase() === 'hidden') {
      values[name] = attr(tag, 'value') || '';
    }
  }
  return values;
}

function formAccepts(html, name) {
  const inputs = html.match(/<input\b[^>]*>/gi) || [];
  return inputs.some((tag) => attr(tag, 'name') === name);
}

function putField(html, form, name, value) {
  if (formAccepts(html, name)) form[name] = value;
}

function pageTitle(html) {
  const match = /<title[^>]*>([\s\S]*?)<\/title>/i.exec(html || '');
  return match ? htmlDecode(match[1]).trim() : 'unknown';
}

function visibleText(html) {
  return String(html || '')
    .replace(/<script[\s\S]*?<\/script>/gi, ' ')
    .replace(/<style[\s\S]*?<\/style>/gi, ' ')
    .replace(/<[^>]+>/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 240);
}

function findContinueLink(html, pageUrl) {
  const anchors = html.match(/<a\b[^>]*>[\s\S]*?<\/a>/gi) || [];
  for (const anchor of anchors) {
    const href = attr(anchor, 'href');
    if (!href) continue;
    const text = anchor.replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' ').trim().toLowerCase();
    if (text.includes('continue') || text.includes('继续') || text.includes('proceed')) {
      return new URL(htmlDecode(href), pageUrl).toString();
    }
  }
  return null;
}

async function waitForVerificationLink(timeoutMs = 45000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const response = await fetch(MAILHOG_BASE + '/api/v2/messages?limit=100', { signal: AbortSignal.timeout(10000) });
      if (response.ok) {
        const body = await response.json();
        const items = Array.isArray(body.items) ? body.items : [];
        for (const item of items) {
          const content = item && item.Content ? item.Content : {};
          const headers = content.Headers || {};
          const toValues = Array.isArray(headers.To) ? headers.To : (headers.To ? [headers.To] : []);
          const recipientMatch = toValues.some((value) => String(value).toLowerCase().includes(EMAIL.toLowerCase()));
          if (!recipientMatch) continue;
          const decoded = decodeQuotedPrintable(content.Body || '');
          const urlPattern = /https?:\/\/[^\s"'<>\\]+/g;
          let match;
          while ((match = urlPattern.exec(decoded))) {
            const candidate = htmlDecode(match[0]);
            if (candidate.includes('action-token') || candidate.includes('login-actions')) {
              return candidate;
            }
          }
        }
      }
    } catch {
      // MailHog may be temporarily unavailable; retry until the deadline.
    }
    await new Promise((resolve) => setTimeout(resolve, 500));
  }
  throw new Error('Timed out waiting for the Keycloak verification email in MailHog');
}

async function driveKeycloak(startUrl, options = {}) {
  const registerMode = Boolean(options.registerMode);
  let page = await http('GET', startUrl, { jar });
  let registerLinkFollowed = false;
  let loginFormSubmitted = false;
  for (let step = 0; step < 40; step += 1) {
    if (page.status >= 300 && page.status < 400) {
      const location = page.headers.get('location');
      if (!location) throw new Error('Keycloak redirect without Location');
      page = await http('GET', new URL(location, page.url).toString(), { jar });
      continue;
    }
    if (page.status !== 200) throw new Error('Keycloak returned HTTP ' + page.status + ' for ' + safeUrl(page.url));
    const html = page.body || '';
    if (html.includes('kc-error-message') || html.includes('Invalid username or password') || html.includes('We are sorry')) {
      throw new Error('Keycloak page contains an error: ' + visibleText(html));
    }
    if (html.includes('id="kc-form-login"') || html.includes("id='kc-form-login'")) {
      if (registerMode && !registerLinkFollowed) {
        const link = findRegisterLink(html, page.url);
        if (link) {
          registerLinkFollowed = true;
          page = await http('GET', link, { jar });
          continue;
        }
      }
      const action = formAction(html, 'kc-form-login');
      if (!action) throw new Error('Login form has no action');
      loginFormSubmitted = true;
      const form = hiddenInputs(html, 'kc-form-login');
      putField(html, form, 'username', EMAIL);
      putField(html, form, 'password', PASSWORD);
      page = await http('POST', new URL(htmlDecode(action), page.url).toString(), { jar, form });
      continue;
    }
    if (html.includes('id="kc-register-form"') || html.includes("id='kc-register-form'")) {
      const action = formAction(html, 'kc-register-form');
      if (!action) throw new Error('Registration form has no action');
      const form = hiddenInputs(html, 'kc-register-form');
      putField(html, form, 'firstName', 'Web');
      putField(html, form, 'lastName', 'E2E');
      putField(html, form, 'email', EMAIL);
      putField(html, form, 'username', EMAIL);
      putField(html, form, 'password', PASSWORD);
      putField(html, form, 'password-confirm', PASSWORD);
      page = await http('POST', new URL(htmlDecode(action), page.url).toString(), { jar, form });
      continue;
    }
    if (html.includes('kc-passwd-update-form')) {
      const action = formAction(html, 'kc-passwd-update-form');
      const form = hiddenInputs(html, 'kc-passwd-update-form');
      putField(html, form, 'password-new', PASSWORD);
      putField(html, form, 'password', PASSWORD);
      putField(html, form, 'password-confirm', PASSWORD);
      page = await http('POST', new URL(htmlDecode(action), page.url).toString(), { jar, form });
      continue;
    }
    const visible = visibleText(html);
    if ((/required-action/i.test(page.url) && /verify your email|verification email|activate your account/i.test(visible)) ||
        (html.includes('kc-info-message') && /verify|verification|email/i.test(visible))) {
      const link = await waitForVerificationLink();
      debug('verification email received');
      page = await http('GET', link, { jar });
      continue;
    }
    const continueLink = findContinueLink(html, page.url);
    if (continueLink) {
      page = await http('GET', continueLink, { jar });
      continue;
    }
    if (safeUrl(page.url).startsWith(BFF_BASE + '/') && !page.url.includes('/auth/callback')) {
      return { page, finalUrl: page.url, loginFormSubmitted };
    }
    throw new Error('Unrecognized Keycloak page: "' + pageTitle(html) + '" at ' + safeUrl(page.url) + ' :: ' + visibleText(html));
  }
  throw new Error('Keycloak flow exceeded the step limit');
}

function findRegisterLink(html, pageUrl) {
  const anchors = html.match(/<a\b[^>]*>[\s\S]*?<\/a>/gi) || [];
  for (const anchor of anchors) {
    const href = attr(anchor, 'href');
    if (href && (href.includes('/registrations') || href.includes('registration'))) {
      return new URL(htmlDecode(href), pageUrl).toString();
    }
  }
  return null;
}

async function isAuthenticated() {
  const response = await http('GET', BFF_BASE + '/api/session', { jar });
  if (response.status !== 200) return false;
  try {
    return Boolean(JSON.parse(response.body).authenticated);
  } catch {
    return false;
  }
}

function assertNoTokenLeak(label, text) {
  const value = String(text || '');
  const jwtLike = /eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}/;
  const bad = jwtLike.test(value) || /"(access|refresh|id)_token"\s*:/.test(value);
  check('no token in ' + label, !bad);
}

function readClientSecret() {
  try {
    const text = fs.readFileSync(SECRET_FILE, 'utf8');
    const match = /^FA_WEB_OIDC_CLIENT_SECRET=(.+)$/m.exec(text);
    return match ? match[1].trim() : '';
  } catch {
    return '';
  }
}

async function apiJson(method, apiPath, body) {
  const response = await http(method, BFF_BASE + apiPath, {
    jar,
    headers: { Accept: 'application/json' },
    json: body === undefined ? undefined : body
  });
  let data = null;
  try {
    data = response.body ? JSON.parse(response.body) : null;
  } catch {
    data = null;
  }
  return { status: response.status, data, body: response.body, headers: response.headers };
}

async function main() {
  fs.mkdirSync(EVIDENCE_DIR, { recursive: true });
  record('=== FitnessAnalyzer website BFF E2E ===');
  record('time=' + startedAt.toISOString());
  record('bff=' + BFF_BASE + ' keycloak=' + KEYCLOAK_BASE + ' mailhog=' + MAILHOG_BASE + ' cloud=' + CLOUD_BASE);
  record('account=' + MASKED_EMAIL + ' clientWorkspaceId=' + CLIENT_WORKSPACE_ID);

  // 0) prerequisites + base state
  const health = await http('GET', BFF_BASE + '/healthz', { jar });
  let healthData = null;
  try { healthData = JSON.parse(health.body); } catch { healthData = null; }
  check('BFF healthz reachable', health.status === 200 && healthData && healthData.service === 'website-bff');
  check('OIDC client secret configured', Boolean(healthData && healthData.configured));
  const anonymousSession = await apiJson('GET', '/api/session');
  check('anonymous /api/session is unauthenticated', anonymousSession.status === 200 && anonymousSession.data && anonymousSession.data.authenticated === false);

  // 1) registration + email verification
  record('--- registration + email verification ---');
  const register = await http('GET', BFF_BASE + '/register', { jar });
  check('register reaches Keycloak registration page', register.status === 200 && /kc-register-form/.test(register.body));
  const registered = await driveKeycloak(BFF_BASE + '/register', { registerMode: true });
  debug('registration flow ended at ' + safeUrl(registered.finalUrl));
  check('registration flow completed without error', Boolean(registered && registered.finalUrl) && registered.page.status === 200);
  const mailhogMessages = await (async () => {
    const response = await fetch(MAILHOG_BASE + '/api/v2/messages?limit=100', { signal: AbortSignal.timeout(10000) });
    const body = await response.json();
    const items = Array.isArray(body.items) ? body.items : [];
    return items.filter((item) => {
      const headers = item && item.Content ? item.Content.Headers || {} : {};
      const to = Array.isArray(headers.To) ? headers.To : (headers.To ? [headers.To] : []);
      return to.some((value) => String(value).toLowerCase().includes(EMAIL.toLowerCase()));
    }).length;
  })();
  check('MailHog received a message for the new account', mailhogMessages >= 1, 'messages=' + mailhogMessages);

  // 2) login (registration may or may not have authenticated already)
  let authenticated = await isAuthenticated();
  if (!authenticated) {
    record('--- login ---');
    await http('GET', BFF_BASE + '/login?returnTo=/account', { jar });
    const loggedIn = await driveKeycloak(BFF_BASE + '/login?returnTo=/account', { registerMode: false });
    debug('login flow ended at ' + safeUrl(loggedIn.finalUrl));
    authenticated = await isAuthenticated();
  }
  check('BFF session is authenticated after login', authenticated);

  const sessionCookie = jar.get('fa_web_session');
  const cookieRaw = sessionCookie ? sessionCookie.raw : '';
  check('session cookie present', Boolean(sessionCookie));
  check('session cookie value is opaque (not a JWT)', Boolean(sessionCookie) && !/eyJ/.test(sessionCookie.value));
  check('session cookie is HttpOnly', /;\s*httponly/i.test(cookieRaw));
  check('session cookie is SameSite=Lax', /;\s*samesite=lax/i.test(cookieRaw));
  check('session cookie is not Secure on local HTTP', !/;\s*secure/i.test(cookieRaw), 'FA_WEB_COOKIE_SECURE=0');

  const sessionInfo = await apiJson('GET', '/api/session');
  check('authenticated /api/session', sessionInfo.status === 200 && sessionInfo.data && sessionInfo.data.authenticated === true);
  assertNoTokenLeak('/api/session', sessionInfo.body);

  const accountPage = await http('GET', BFF_BASE + '/account', { jar });
  check('account page returns 200', accountPage.status === 200);
  check('account page does not embed tokens', !/eyJ[A-Za-z0-9_-]{10,}\./.test(accountPage.body) && !/access_token|refresh_token|id_token/.test(accountPage.body));
  check('account page uses a safe Referrer-Policy', (accountPage.headers.get('referrer-policy') || '') === 'strict-origin-when-cross-origin');
  assertNoTokenLeak('/account', accountPage.body);

  const homePage = await http('GET', BFF_BASE + '/', { jar });
  check('homepage keeps account navigation', homePage.status === 200 && homePage.body.includes('/account') && homePage.body.includes('/login'));
  const accountJs = await http('GET', BFF_BASE + '/account.js', { jar });
  const accountCss = await http('GET', BFF_BASE + '/account.css', { jar });
  check('frontend script has no localStorage/sessionStorage token persistence',
    accountJs.status === 200 && !/localStorage|sessionStorage/.test(accountJs.body));
  const secret = readClientSecret();
  if (secret) {
    const servedBodies = [homePage.body, accountPage.body, accountJs.body, accountCss.body, sessionInfo.body];
    check('served pages/scripts do not contain the OIDC client secret', servedBodies.every((body) => !String(body).includes(secret)));
  } else {
    check('OIDC client secret file readable for leak scan', false, SECRET_FILE);
  }

  // 3) account profile
  record('--- account profile ---');
  const me = await apiJson('GET', '/api/me');
  check('/api/me returns account', me.status === 200 && me.data && me.data.account && me.data.account.email === EMAIL, 'status=' + me.status);
  check('account status is ACTIVE', Boolean(me.data && me.data.account && me.data.account.status === 'ACTIVE'));
  assertNoTokenLeak('/api/me', me.body);
  const newDisplayName = 'BFF E2E ' + STAMP;
  const patched = await apiJson('PATCH', '/api/me', { displayName: newDisplayName, locale: 'zh-CN', timezone: 'Asia/Shanghai' });
  check('PATCH /api/me updates profile', patched.status === 200 && patched.data && patched.data.account && patched.data.account.displayName === newDisplayName);
  const meAfter = await apiJson('GET', '/api/me');
  check('profile update persisted', meAfter.status === 200 && meAfter.data.account.displayName === newDisplayName && meAfter.data.account.timezone === 'Asia/Shanghai');

  // 4) workspace binding
  record('--- workspace binding ---');
  const beforeWorkspaces = await apiJson('GET', '/api/workspaces');
  check('/api/workspaces returns a list', beforeWorkspaces.status === 200 && Array.isArray(beforeWorkspaces.data.workspaces));
  const bound = await apiJson('POST', '/api/workspaces', {
    clientWorkspaceId: CLIENT_WORKSPACE_ID,
    displayName: 'Website E2E Workspace',
    schemaVersion: 20
  });
  check('POST /api/workspaces binds a workspace', (bound.status === 201 || bound.status === 200) && bound.data && bound.data.workspace && bound.data.workspace.id, 'status=' + bound.status);
  const workspaceId = bound.data && bound.data.workspace ? bound.data.workspace.id : null;
  const afterWorkspaces = await apiJson('GET', '/api/workspaces');
  const foundWorkspace = afterWorkspaces.data && Array.isArray(afterWorkspaces.data.workspaces)
    ? afterWorkspaces.data.workspaces.find((item) => item.id === workspaceId)
    : null;
  check('workspace list contains the binding', Boolean(foundWorkspace) && foundWorkspace.clientWorkspaceId === CLIENT_WORKSPACE_ID && foundWorkspace.state === 'ACTIVE');

  // 5) devices
  record('--- devices ---');
  const emptyDevices = await apiJson('GET', '/api/devices?workspaceId=' + encodeURIComponent(workspaceId));
  check('/api/devices is usable before device registration', emptyDevices.status === 200 && Array.isArray(emptyDevices.data.devices) && (emptyDevices.data.requiresDeviceRegistration === true || emptyDevices.data.devices.length === 0));
  const registeredDevice = await apiJson('POST', '/api/devices', {
    workspaceId,
    name: 'BFF E2E Browser',
    platform: 'BROWSER'
  });
  check('POST /api/devices registers a device', registeredDevice.status === 201 && registeredDevice.data && registeredDevice.data.device && registeredDevice.data.device.id, 'status=' + registeredDevice.status);
  const deviceId = registeredDevice.data && registeredDevice.data.device ? registeredDevice.data.device.id : null;
  const listedDevices = await apiJson('GET', '/api/devices?workspaceId=' + encodeURIComponent(workspaceId));
  const activeDevice = listedDevices.data && Array.isArray(listedDevices.data.devices)
    ? listedDevices.data.devices.find((item) => item.id === deviceId)
    : null;
  check('device list contains ACTIVE device', Boolean(activeDevice) && activeDevice.state === 'ACTIVE' && activeDevice.platform === 'BROWSER');
  check('device registration created an IdP-backed session', Boolean(registeredDevice.data && registeredDevice.data.registration && registeredDevice.data.registration.sessionId) || Boolean(activeDevice && activeDevice.deviceKey));
  const revoked = await apiJson('DELETE', '/api/devices/' + encodeURIComponent(workspaceId) + '/' + encodeURIComponent(deviceId));
  check('DELETE /api/devices revokes the device', revoked.status === 204);
  const devicesAfterRevoke = await apiJson('GET', '/api/devices?workspaceId=' + encodeURIComponent(workspaceId));
  const revokedDevice = devicesAfterRevoke.data && Array.isArray(devicesAfterRevoke.data.devices)
    ? devicesAfterRevoke.data.devices.find((item) => item.id === deviceId)
    : null;
  const registrationRequiredAfterRevoke = Boolean(devicesAfterRevoke.data && devicesAfterRevoke.data.requiresDeviceRegistration === true);
  check('revoked device session can no longer list devices',
    registrationRequiredAfterRevoke || (Boolean(revokedDevice) && revokedDevice.state === 'REVOKED' && Boolean(revokedDevice.revokedAt)));
  if (registrationRequiredAfterRevoke) {
    const replayRegistration = await apiJson('POST', '/api/devices', {
      workspaceId,
      name: 'BFF E2E Browser',
      platform: 'BROWSER'
    });
    check('re-registering a revoked device session is rejected', replayRegistration.status === 409 && replayRegistration.data && replayRegistration.data.code === 'device_revoked');
  }

  // 6) negative authentication checks
  record('--- security checks ---');
  const freshJar = new CookieJar();
  const anonMe = await http('GET', BFF_BASE + '/api/me', { jar: freshJar, headers: { Accept: 'application/json' } });
  check('unauthenticated /api/me returns 401', anonMe.status === 401);
  assertNoTokenLeak('401 response', anonMe.body);
  const badCallback = await http('GET', BFF_BASE + '/auth/callback?state=bogus&code=bogus', { jar: freshJar });
  check('tampered callback state is rejected', badCallback.status === 400);
  check('tampered callback sets no session', !freshJar.get('fa_web_session'));
  assertNoTokenLeak('tampered callback response', badCallback.body);

  const loginCsrfJar = new CookieJar();
  const loginStart = await http('GET', BFF_BASE + '/login', { jar: loginCsrfJar, followRedirects: false });
  const loginLocation = loginStart.headers.get('location') || '';
  check('login start returns a Keycloak redirect with state', loginStart.status === 302 && loginLocation.includes('state='));
  const stateValue = new URL(loginLocation).searchParams.get('state');
  const otherBrowserJar = new CookieJar();
  const forgedCallback = await http('GET', BFF_BASE + '/auth/callback?state=' + encodeURIComponent(stateValue) + '&code=fake', { jar: otherBrowserJar });
  check('callback state must be bound to the browser cookie (login CSRF)', forgedCallback.status === 400 && !otherBrowserJar.get('fa_web_session'));

  const crossSiteLogout = await http('POST', BFF_BASE + '/api/logout', {
    jar: new CookieJar(),
    headers: { Origin: 'https://evil.test', Accept: 'application/json' },
    json: {}
  });
  check('cross-site logout is rejected by the Origin check', crossSiteLogout.status === 403);

  // 7) logout + server-side session invalidation
  record('--- logout ---');
  const oldSessionCookie = sessionCookie ? sessionCookie.value : '';
  const logout = await apiJson('POST', '/api/logout');
  check('POST /api/logout succeeds', logout.status === 200 && logout.data && logout.data.ok === true);
  check('refresh token revocation reported', Boolean(logout.data && logout.data.revocation && logout.data.revocation.refreshToken === 'ok'), logout.data && logout.data.revocation ? 'refresh=' + logout.data.revocation.refreshToken + ' access=' + logout.data.revocation.accessToken : 'no revocation data');
  const afterLogoutSession = await apiJson('GET', '/api/session');
  check('/api/session is unauthenticated after logout', afterLogoutSession.status === 200 && afterLogoutSession.data.authenticated === false);
  const replayJar = new CookieJar();
  replayJar.cookies.set('fa_web_session', { value: oldSessionCookie, raw: '' });
  const replay = await http('GET', BFF_BASE + '/api/me', { jar: replayJar, headers: { Accept: 'application/json' } });
  check('replayed session cookie is rejected', replay.status === 401);

  // The browser naturally follows a same-site redirect back to the account page.
  const logoutRedirect = logout.data && logout.data.redirectTo ? logout.data.redirectTo : '';
  check('logout redirects to the account page', logoutRedirect === '/account?loggedOut=1');
  check('logout redirect does not leak tokens', !/id_token_hint|access_token|refresh_token/.test(logoutRedirect));
  const afterLogoutPage = await http('GET', BFF_BASE + logoutRedirect, { jar });
  check('account page renders after logout', afterLogoutPage.status === 200 && afterLogoutPage.body.includes('尚未登录'));

  // 7b) login again with the verified account (fresh Keycloak SSO session)
  record('--- login with verified account ---');
  const secondLogin = await driveKeycloak(BFF_BASE + '/login?returnTo=/account&prompt=login', { registerMode: false });
  check('login flow completed without error', Boolean(secondLogin && secondLogin.finalUrl) && secondLogin.page.status === 200);
  check('login submitted the Keycloak credential form', Boolean(secondLogin && secondLogin.loginFormSubmitted));
  check('verified account logs in', await isAuthenticated());
  const meAfterLogin = await apiJson('GET', '/api/me');
  check('login resolves the same account email', meAfterLogin.status === 200 && meAfterLogin.data.account.email === EMAIL);
  // Real-browser regression: Chrome may send Origin: null for a same-origin form POST
  // from a page with a restrictive Referrer-Policy. The logout form must still work.
  const formLogout = await http('POST', BFF_BASE + '/logout', {
    jar,
    headers: { Origin: 'null', 'Sec-Fetch-Site': 'same-origin' },
    followRedirects: false
  });
  check('form logout with browser Origin:null (Sec-Fetch-Site:same-origin) is accepted', formLogout.status === 303);
  check('form logout redirects to the account page', (formLogout.headers.get('location') || '') === '/account?loggedOut=1');
  check('form logout clears the session cookie', (formLogout.setCookies || []).some((cookie) => /fa_web_session=/i.test(cookie) && /max-age=0/i.test(cookie)));
  check('form logout clears the server session', (await apiJson('GET', '/api/session')).data.authenticated === false);
  const formLogoutTarget = formLogout.headers.get('location');
  if (formLogoutTarget) {
    const afterFormLogoutPage = await http('GET', new URL(formLogoutTarget, BFF_BASE).toString(), { jar });
    check('account page renders after form logout', afterFormLogoutPage.status === 200 && afterFormLogoutPage.body.includes('尚未登录'));
  }

  // 8) service-unavailable page state (separate BFF with unreachable issuer)
  record('--- service unavailable state ---');
  const childEnv = Object.assign({}, process.env, {
    FA_WEB_PORT: '8091',
    FA_WEB_BIND: '127.0.0.1',
    FA_WEB_OIDC_ISSUER: 'http://127.0.0.1:8199/realms/unreachable'
  });
  const child = spawn(process.execPath, [path.join(SERVER_DIR, 'server.mjs')], {
    cwd: SERVER_DIR,
    env: childEnv,
    stdio: ['ignore', 'pipe', 'pipe']
  });
  let childLog = '';
  child.stdout.on('data', (chunk) => { childLog += chunk.toString(); });
  child.stderr.on('data', (chunk) => { childLog += chunk.toString(); });
  try {
    let ready = false;
    for (let attempt = 0; attempt < 40; attempt += 1) {
      await new Promise((resolve) => setTimeout(resolve, 250));
      try {
        const probe = await fetch('http://127.0.0.1:8091/healthz', { signal: AbortSignal.timeout(1000) });
        if (probe.ok) { ready = true; break; }
      } catch {
        // wait for the child server
      }
    }
    check('degraded BFF starts without Keycloak', ready);
    if (ready) {
      const unavailable = await http('GET', 'http://127.0.0.1:8091/login', { jar: new CookieJar() });
      check('login page shows service-unavailable state when IdP is down', unavailable.status === 503 && /账号服务暂不可用/.test(unavailable.body));
      assertNoTokenLeak('service-unavailable page', unavailable.body);
    }
  } finally {
    child.kill('SIGTERM');
    await new Promise((resolve) => setTimeout(resolve, 300));
  }

  // 9) evidence log from the main BFF must show token revocation
  const logPath = path.join(SERVER_DIR, 'logs', 'website-server.log');
  let logText = '';
  try { logText = fs.readFileSync(logPath, 'utf8'); } catch { logText = ''; }
  const logoutLines = logText.split(/\r?\n/).filter((line) => line.includes('"event":"logout"'));
  const lastLogout = logoutLines.length ? logoutLines[logoutLines.length - 1] : '';
  check('BFF log records refresh-token revocation ok', lastLogout.includes('"refresh_revocation":"ok"'), lastLogout ? 'event=logout' : 'No logout log line');

  const failed = results.filter((item) => !item.ok);
  record('=== summary ===');
  record('total=' + results.length + ' passed=' + (results.length - failed.length) + ' failed=' + failed.length);
  if (failed.length) {
    for (const item of failed) record('FAILED: ' + item.name + (item.detail ? ' :: ' + item.detail : ''));
    record('E2E_RESULT=FAIL');
  } else {
    record('E2E_RESULT=PASS');
  }
  record('account=' + MASKED_EMAIL + ' workspace=' + (workspaceId || 'none') + ' device=' + (deviceId || 'none'));
  return failed.length ? 1 : 0;
}

main().then((code) => {
  const evidencePath = path.join(EVIDENCE_DIR, 'e2e-' + startedAt.toISOString().replace(/[:.]/g, '-') + '.log');
  try {
    fs.writeFileSync(evidencePath, evidenceLines.join('\n') + '\n', 'utf8');
    console.log('evidence=' + evidencePath);
  } catch (error) {
    console.error('failed to write evidence file: ' + error.message);
  }
  process.exit(code);
}).catch((error) => {
  record('E2E_RESULT=FAIL');
  record('error=' + (error && error.message ? error.message : String(error)));
  const evidencePath = path.join(EVIDENCE_DIR, 'e2e-' + startedAt.toISOString().replace(/[:.]/g, '-') + '.log');
  try { fs.writeFileSync(evidencePath, evidenceLines.join('\n') + '\n', 'utf8'); } catch { /* ignore */ }
  console.error(error && error.stack ? error.stack : error);
  process.exit(1);
});
