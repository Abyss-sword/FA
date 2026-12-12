import crypto from 'node:crypto';

export class HttpError extends Error {
  constructor(status, code, message, details = null) {
    super(message);
    this.name = 'HttpError';
    this.status = status;
    this.code = code;
    this.details = details;
  }
}

export function parseCookies(header) {
  const result = {};
  if (!header) return result;
  for (const part of String(header).split(';')) {
    const index = part.indexOf('=');
    if (index <= 0) continue;
    const name = part.slice(0, index).trim();
    if (!name || name.startsWith('$')) continue;
    let value = part.slice(index + 1).trim();
    try {
      value = decodeURIComponent(value);
    } catch {
      // Keep the raw value when malformed percent encoding is present.
    }
    result[name] = value;
  }
  return result;
}

export function serializeCookie(name, value, options = {}) {
  const parts = [name + '=' + encodeURIComponent(value || '')];
  if (options.maxAge !== undefined) parts.push('Max-Age=' + Math.max(0, Math.floor(options.maxAge)));
  parts.push('Path=' + (options.path || '/'));
  if (options.httpOnly !== false) parts.push('HttpOnly');
  if (options.secure) parts.push('Secure');
  if (options.sameSite) parts.push('SameSite=' + options.sameSite);
  return parts.join('; ');
}

export function isSafeReturnTo(value, fallback = '/account') {
  if (typeof value !== 'string') return fallback;
  const text = value.trim();
  if (!text || text.length > 512) return fallback;
  if (!text.startsWith('/') || text.startsWith('//') || text.startsWith('/\\')) return fallback;
  if (/[\\\u0000-\u001f\u007f]/.test(text)) return fallback;
  return text;
}

export function escapeHtml(value) {
  return String(value === null || value === undefined ? '' : value)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

export function timingSafeEqualStrings(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false;
  const left = Buffer.from(a);
  const right = Buffer.from(b);
  if (left.length !== right.length) return false;
  return crypto.timingSafeEqual(left, right);
}

export async function readRawBody(req, options = {}) {
  const limit = options.limit || 64 * 1024;
  const contentType = String(req.headers['content-type'] || '');
  if (options.contentType && !contentType.toLowerCase().includes(options.contentType)) {
    throw new HttpError(415, 'unsupported_media_type', 'Content-Type must be ' + options.contentType);
  }
  const chunks = [];
  let total = 0;
  for await (const chunk of req) {
    total += chunk.length;
    if (total > limit) {
      // Drain the rest without buffering it so the client gets a clean 413.
      req.resume();
      throw new HttpError(413, 'payload_too_large', 'Request body exceeds ' + limit + ' bytes');
    }
    chunks.push(chunk);
  }
  return { buffer: Buffer.concat(chunks), total, text: Buffer.concat(chunks).toString('utf8') };
}

export async function readJsonBody(req, options = {}) {
  const limit = options.limit || 64 * 1024;
  const contentType = String(req.headers['content-type'] || '');
  if (!contentType.toLowerCase().includes('application/json')) {
    throw new HttpError(415, 'unsupported_media_type', 'Content-Type must be application/json');
  }
  const { text, total } = await readRawBody(req, { limit });
  if (total === 0) return {};
  try {
    const parsed = JSON.parse(text);
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      throw new HttpError(400, 'invalid_request', 'JSON body must be an object');
    }
    return parsed;
  } catch (error) {
    if (error instanceof HttpError) throw error;
    throw new HttpError(400, 'invalid_request', 'Request body is not valid JSON');
  }
}

export async function readUrlEncodedBody(req, options = {}) {
  const limit = options.limit || 64 * 1024;
  const contentType = String(req.headers['content-type'] || '');
  if (!contentType.toLowerCase().includes('application/x-www-form-urlencoded')) {
    throw new HttpError(415, 'unsupported_media_type', 'Content-Type must be application/x-www-form-urlencoded');
  }
  const { text, total } = await readRawBody(req, { limit });
  if (total === 0) return {};
  const params = new URLSearchParams(text);
  const result = {};
  for (const [key, value] of params) {
    if (key.length > 80) continue;
    result[key] = value;
  }
  return result;
}

export function isUuid(value) {
  return typeof value === 'string' && /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/.test(value);
}

export function isPlainObject(value) {
  return Boolean(value) && typeof value === 'object' && !Array.isArray(value);
}
