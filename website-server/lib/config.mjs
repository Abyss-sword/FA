import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const SERVER_DIR = path.dirname(path.dirname(fileURLToPath(import.meta.url)));
export const REPO_ROOT = path.dirname(SERVER_DIR);

export class ConfigError extends Error {
  constructor(message) {
    super(message);
    this.name = 'ConfigError';
  }
}

function stripBom(text) {
  return text.charCodeAt(0) === 0xfeff ? text.slice(1) : text;
}

/** Parses the small KEY=VALUE file written by scripts/dev/Configure-WebClient.ps1. */
export function parseEnvFile(text) {
  const values = {};
  for (const rawLine of stripBom(String(text || '')).split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#')) continue;
    const index = line.indexOf('=');
    if (index <= 0) continue;
    const key = line.slice(0, index).trim();
    let value = line.slice(index + 1).trim();
    if ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith("'") && value.endsWith("'"))) {
      value = value.slice(1, -1);
    }
    if (/^[A-Za-z_][A-Za-z0-9_]*$/.test(key)) values[key] = value;
  }
  return values;
}

function readInt(value, fallback, min, max, name) {
  if (value === undefined || value === null || String(value).trim() === '') return fallback;
  const parsed = Number.parseInt(String(value).trim(), 10);
  if (!Number.isInteger(parsed) || parsed < min || parsed > max) {
    throw new ConfigError(name + ' must be an integer in [' + min + ', ' + max + '], got: ' + value);
  }
  return parsed;
}

function readBool(value, fallback) {
  if (value === undefined || value === null || String(value).trim() === '') return fallback;
  const text = String(value).trim().toLowerCase();
  if (['1', 'true', 'yes', 'on'].includes(text)) return true;
  if (['0', 'false', 'no', 'off'].includes(text)) return false;
  return fallback;
}

/** Relative deployment paths are resolved against the repository root, never the shell cwd. */
function resolvePath(value, base) {
  if (!value) return null;
  return path.normalize(path.isAbsolute(value) ? value : path.resolve(base, value));
}

/**
 * Loads configuration from (in priority order): process environment, the git-ignored
 * .local-cloud/website-server.env file, then safe local defaults.
 *
 * The client secret is required only to start an interactive login. The server can still boot
 * without it so the operator can see a clear "not configured" response from /healthz.
 */
export function loadConfig(options = {}) {
  const env = options.env || process.env;
  const production = env.FA_WEB_MODE === 'production';
  const repoRoot = options.repoRoot || REPO_ROOT;
  const serverDir = path.join(repoRoot, 'website-server');
  const envFile = path.join(repoRoot, '.local-cloud', 'website-server.env');
  let fileValues = {};
  if (!production && fs.existsSync(envFile)) {
    fileValues = parseEnvFile(fs.readFileSync(envFile, 'utf8'));
  }
  const get = (name, fallback) => {
    if (env[name + '_FILE']) return fs.readFileSync(env[name + '_FILE'], 'utf8').trim();
    const fromEnv = env[name];
    if (fromEnv !== undefined && String(fromEnv).trim() !== '') return String(fromEnv).trim();
    const fromFile = fileValues[name];
    if (fromFile !== undefined && String(fromFile).trim() !== '') return String(fromFile).trim();
    return fallback;
  };

  const port = readInt(get('FA_WEB_PORT', '8090'), 8090, 1, 65535, 'FA_WEB_PORT');
  const bind = get('FA_WEB_BIND', '127.0.0.1');
  if (bind !== '127.0.0.1' && !(production && bind === '0.0.0.0')) {
    throw new ConfigError('FA_WEB_BIND must be 127.0.0.1 for this local development BFF (got: ' + bind + ')');
  }
  const issuer = get('FA_WEB_OIDC_ISSUER', 'http://127.0.0.1:8180/realms/fitnessanalyzer').replace(/\/+$/, '');
  const clientId = get('FA_WEB_OIDC_CLIENT_ID', 'fitnessanalyzer-web');
  const clientSecret = get('FA_WEB_OIDC_CLIENT_SECRET', '');
  const redirectUri = get('FA_WEB_REDIRECT_URI', 'http://127.0.0.1:' + port + '/auth/callback');
  const postLogoutRedirectUri = get('FA_WEB_POST_LOGOUT_REDIRECT_URI', 'http://127.0.0.1:' + port + '/');
  const cloudApiBase = get('FA_WEB_CLOUD_API_BASE', 'http://127.0.0.1:8081').replace(/\/+$/, '');
  const cookieSecure = readBool(get('FA_WEB_COOKIE_SECURE', '0'), false);
  const sessionTtlMs = readInt(get('FA_WEB_SESSION_TTL_SECONDS', String(8 * 60 * 60)), 8 * 60 * 60, 300, 7 * 24 * 60 * 60, 'FA_WEB_SESSION_TTL_SECONDS') * 1000;
  const authFlowTtlMs = readInt(get('FA_WEB_AUTH_FLOW_TTL_SECONDS', '600'), 600, 60, 3600, 'FA_WEB_AUTH_FLOW_TTL_SECONDS') * 1000;
  const scopes = get('FA_WEB_OIDC_SCOPES', 'openid profile email');

  let redirectOrigin;
  try {
    redirectOrigin = new URL(redirectUri).origin;
  } catch {
    throw new ConfigError('FA_WEB_REDIRECT_URI must be an absolute http(s) URL: ' + redirectUri);
  }
  if (!production && !/^http:\/\/127\.0\.0\.1:\d+$/.test(redirectOrigin)) {
    throw new ConfigError('FA_WEB_REDIRECT_URI must point at http://127.0.0.1:<port> for local development: ' + redirectUri);
  }

  const tlsCertFile = get('FA_WEB_TLS_CERT_FILE', '');
  const tlsKeyFile = get('FA_WEB_TLS_KEY_FILE', '');
  const sessionIdleMs = readInt(get('FA_WEB_SESSION_IDLE_SECONDS','1800'),1800,60,86400,'FA_WEB_SESSION_IDLE_SECONDS')*1000;
  const maxSessions = readInt(get('FA_WEB_MAX_SESSIONS','500'),500,1,10000,'FA_WEB_MAX_SESSIONS');

  const websiteDir = path.join(repoRoot, 'website');
  const dataDir = resolvePath(get('FA_WEB_DATA_DIR', ''), repoRoot) || path.join(repoRoot, '.local-cloud', 'website-data');
  const releasesDir = resolvePath(get('FITNESSANALYZER_RELEASES_DIR', ''), repoRoot) || path.join(repoRoot, 'dist', 'release-3.5-beta');
  const releasesManifest = resolvePath(get('FITNESSANALYZER_RELEASES_MANIFEST', ''), repoRoot) || path.join(releasesDir, 'releases.json');
  const mobileDir = resolvePath(get('FITNESSANALYZER_MOBILE_DIR', ''), repoRoot) || path.join(repoRoot, 'src', 'resources', 'mobile');

  const feedbackPerHour = readInt(get('FA_WEB_FEEDBACK_PER_HOUR', '5'), 5, 1, 1000, 'FA_WEB_FEEDBACK_PER_HOUR');
  const feedbackMaxBytes = readInt(get('FA_WEB_FEEDBACK_MAX_BYTES', String(16 * 1024)), 16 * 1024, 1024, 64 * 1024, 'FA_WEB_FEEDBACK_MAX_BYTES');
  const feedback = Object.freeze({
    enabled: readBool(get('FA_WEB_FEEDBACK_ENABLED', '1'), true),
    perHour: feedbackPerHour,
    maxBytes: feedbackMaxBytes,
    maxMessageLength: 4000,
    maxEmailLength: 254,
    file: path.join(dataDir, 'feedback.jsonl')
  });

  const smtpPort = readInt(get('FA_WEB_SMTP_PORT', '587'), 587, 1, 65535, 'FA_WEB_SMTP_PORT');
  const smtpSecure = readBool(get('FA_WEB_SMTP_SECURE', String(smtpPort === 465)), smtpPort === 465);
  const smtp = Object.freeze({
    host: get('FA_WEB_SMTP_HOST', ''),
    port: smtpPort,
    user: get('FA_WEB_SMTP_USER', ''),
    password: get('FA_WEB_SMTP_PASSWORD', ''),
    from: get('FA_WEB_SMTP_FROM', get('FA_SMTP_FROM', '')),
    to: get('FA_WEB_SMTP_TO', get('FA_FEEDBACK_TO', '')),
    secure: smtpSecure,
    starttls: readBool(get('FA_WEB_SMTP_STARTTLS', '1'), true),
    timeoutMs: readInt(get('FA_WEB_SMTP_TIMEOUT_MS', '5000'), 5000, 500, 30000, 'FA_WEB_SMTP_TIMEOUT_MS')
  });

  if (production) {
    for (const value of [issuer, redirectUri, postLogoutRedirectUri, cloudApiBase]) {
      if (new URL(value).protocol !== 'https:') throw new ConfigError('Production account endpoints require HTTPS');
    }
    if (!cookieSecure || !clientSecret || clientSecret.length < 32 || !tlsCertFile || !tlsKeyFile)
      throw new ConfigError('Production requires secure cookies, a unique client secret and TLS certificate/key files');
    if (new URL(postLogoutRedirectUri).origin !== redirectOrigin) throw new ConfigError('Logout redirect must use the website origin');
    for(const file of [tlsCertFile,tlsKeyFile]) if(!fs.existsSync(file)) throw new ConfigError('TLS file is missing');
  }

  const feedbackEnabled = feedback.enabled;
  const smtpEnabled = feedbackEnabled && Boolean(smtp.host && smtp.from && smtp.to);

  return Object.freeze({
    repoRoot,
    production, tlsCertFile, tlsKeyFile, sessionIdleMs, maxSessions,
    serverDir,
    websiteDir,
    envFile,
    dataDir,
    releasesDir,
    releasesManifest,
    websiteReleasesManifest: path.join(websiteDir, 'releases.json'),
    mobileDir,
    releasesCacheTtlMs: 15000,
    port,
    bind,
    origin: redirectOrigin,
    issuer,
    clientId,
    clientSecret,
    hasClientSecret: clientSecret.length > 0,
    redirectUri,
    postLogoutRedirectUri,
    cloudApiBase,
    cookieSecure,
    sessionTtlMs,
    authFlowTtlMs,
    scopes,
    trustProxy: readBool(get('FA_WEB_TRUST_PROXY', '0'), false),
    feedback,
    smtp,
    hasSmtp: smtpEnabled,
    clockSkewSeconds: 60,
    cloudTimeoutMs: 8000,
    httpTimeoutMs: 8000,
    syncTimeoutMs: 15000,
    sessionCookieName: 'fa_web_session',
    oauthCookieName: 'fa_web_oauth',
    userAgent: 'FitnessAnalyzer-Website-BFF/0.1'
  });
}
