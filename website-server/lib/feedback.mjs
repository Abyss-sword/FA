import fs from 'node:fs';
import fsp from 'node:fs/promises';
import path from 'node:path';
import crypto from 'node:crypto';
import net from 'node:net';
import tls from 'node:tls';
import { HttpError } from './http-util.mjs';

export const FEEDBACK_CATEGORIES = Object.freeze(['bug', 'feature', 'data', 'account', 'other']);
export const FEEDBACK_CATEGORY_LABELS = Object.freeze({
  bug: '问题报告',
  feature: '功能建议',
  data: '数据与导入导出',
  account: '账号与云服务',
  other: '其他反馈'
});

const EMAIL_RE = /^[^\s@<>()\[\]\\,;:]+@[^\s@<>()\[\]\\,;:]+\.[A-Za-z0-9-]{2,}$/;

function stripControl(value, { keepNewlines = false } = {}) {
  let text = String(value === undefined || value === null ? '' : value).replace(/\r\n?/g, '\n');
  text = keepNewlines
    ? text.replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/g, '')
    : text.replace(/[\u0000-\u001f\u007f]/g, ' ');
  return text.trim();
}

export function validateFeedbackBody(body) {
  if (!body || typeof body !== 'object' || Array.isArray(body)) {
    throw new HttpError(400, 'validation_error', '反馈内容格式不正确');
  }
  // A hidden field humans do not fill. Do not echo it back.
  if (body.website !== undefined && stripControl(body.website) !== '') {
    throw new HttpError(400, 'validation_error', '反馈未通过校验，请刷新页面后重试');
  }
  const category = stripControl(body.category).toLowerCase();
  if (!FEEDBACK_CATEGORIES.includes(category)) {
    throw new HttpError(400, 'validation_error', '请选择反馈类型');
  }
  const message = stripControl(body.message, { keepNewlines: true });
  if (message.length < 10) throw new HttpError(400, 'validation_error', '反馈内容至少需要 10 个字符');
  if (message.length > 4000) throw new HttpError(400, 'validation_error', '反馈内容不能超过 4000 个字符');
  let email = stripControl(body.email);
  if (email) {
    if (email.length > 254 || !EMAIL_RE.test(email)) {
      throw new HttpError(400, 'validation_error', '邮箱格式不正确（可留空）');
    }
    email = email.toLowerCase();
  } else {
    email = null;
  }
  const version = stripControl(body.version).slice(0, 64) || null;
  const page = stripControl(body.page).slice(0, 200) || null;
  const contactAllowed = body.contactAllowed === true || body.contactAllowed === 'true' || body.contactAllowed === 'on' || body.contactAllowed === '1';
  return { category, message, email, version, page, contactAllowed };
}

/** Sliding-window limiter: maxPerHour submissions per client hash, in memory. */
export class FeedbackRateLimiter {
  constructor(options = {}) {
    this.maxPerHour = Number.isInteger(options.maxPerHour) && options.maxPerHour > 0 ? options.maxPerHour : 5;
    this.windowMs = options.windowMs || 60 * 60 * 1000;
    this.now = options.now || (() => Date.now());
    this.hits = new Map();
    this.lastSweep = 0;
  }

  take(key) {
    const timestamp = this.now();
    this.sweep(timestamp);
    const list = (this.hits.get(key) || []).filter((at) => timestamp - at < this.windowMs);
    if (list.length >= this.maxPerHour) {
      const retryAfterMs = Math.max(1000, this.windowMs - (timestamp - list[0]));
      return { allowed: false, retryAfterSeconds: Math.ceil(retryAfterMs / 1000), remaining: 0 };
    }
    list.push(timestamp);
    this.hits.set(key, list);
    return { allowed: true, retryAfterSeconds: 0, remaining: this.maxPerHour - list.length };
  }

  sweep(timestamp = this.now()) {
    if (timestamp - this.lastSweep < 60 * 1000) return;
    this.lastSweep = timestamp;
    for (const [key, list] of this.hits) {
      const fresh = list.filter((at) => timestamp - at < this.windowMs);
      if (fresh.length === 0) this.hits.delete(key); else this.hits.set(key, fresh);
    }
  }

  get size() { return this.hits.size; }
}

export function clientKey(ip, salt) {
  return crypto.createHash('sha256').update(String(salt || 'fa-feedback') + '|' + String(ip || 'unknown')).digest('hex').slice(0, 40);
}

export function buildFeedbackRecord(fields, meta = {}) {
  const receivedAt = new Date().toISOString();
  return {
    id: crypto.randomUUID(),
    receivedAt,
    category: fields.category,
    message: fields.message,
    email: fields.email,
    contactAllowed: fields.contactAllowed,
    version: fields.version,
    page: fields.page,
    source: 'website',
    ipHash: meta.ipHash || null,
    userAgent: String(meta.userAgent || '').slice(0, 300) || null
  };
}

export async function appendFeedback(filePath, record) {
  await fsp.mkdir(path.dirname(filePath), { recursive: true, mode: 0o700 });
  await fsp.appendFile(filePath, JSON.stringify(record) + '\n', { mode: 0o600 });
  return record;
}

export function encodedSubject(text) {
  return '=?UTF-8?B?' + Buffer.from(String(text), 'utf8').toString('base64') + '?=';
}

export function buildFeedbackEmail(record, options = {}) {
  const from = options.from || 'website@localhost';
  const to = options.to || from;
  const label = FEEDBACK_CATEGORY_LABELS[record.category] || record.category;
  const subject = encodedSubject('[FitnessAnalyzer 反馈] ' + label + ' · ' + record.id);
  const lines = [
    '反馈 ID: ' + record.id,
    '时间: ' + record.receivedAt,
    '类型: ' + label + ' (' + record.category + ')',
    '版本: ' + (record.version || '未提供'),
    '页面: ' + (record.page || '未提供'),
    '可邮件联系: ' + (record.contactAllowed ? '是' : '否'),
    '联系邮箱: ' + (record.email || '未提供'),
    '',
    '内容:',
    record.message
  ];
  const body = Buffer.from(lines.join('\n'), 'utf8').toString('base64');
  const headers = [
    'From: ' + from,
    'To: ' + to,
    'Subject: ' + subject,
    'Date: ' + new Date().toUTCString(),
    'MIME-Version: 1.0',
    'Content-Type: text/plain; charset=UTF-8',
    'Content-Transfer-Encoding: base64',
    'Message-ID: <' + record.id + '@fitnessanalyzer.local>'
  ];
  return headers.join('\r\n') + '\r\n\r\n' + body.replace(/(.{76})/g, '$1\r\n') + '\r\n';
}

function createSmtpReader(socket) {
  let buffer = '';
  let waiting = null;
  const replies = [];
  socket.setEncoding('utf8');
  socket.on('data', (chunk) => {
    buffer += chunk;
    let index;
    while ((index = buffer.indexOf('\n')) >= 0) {
      const line = buffer.slice(0, index + 1);
      buffer = buffer.slice(index + 1);
      replies.push(line.replace(/\r?\n$/, ''));
      if (/^\d{3} /.test(line)) {
        const current = waiting;
        waiting = null;
        if (current) current.resolve({ lines: replies.splice(0), code: Number(line.slice(0, 3)) });
      }
    }
  });
  socket.on('error', (error) => {
    if (waiting) { const current = waiting; waiting = null; current.reject(error); }
  });
  socket.on('close', () => {
    if (waiting) { const current = waiting; waiting = null; current.reject(new Error('SMTP connection closed')); }
  });
  return function nextReply() {
    return new Promise((resolve, reject) => { waiting = { resolve, reject }; });
  };
}

async function smtpSession(options, message) {
  const timeoutMs = options.timeoutMs || 5000;
  let socket = options.secure
    ? tls.connect({ host: options.host, port: options.port, servername: options.host, rejectUnauthorized: true })
    : net.connect({ host: options.host, port: options.port });
  socket.setTimeout(timeoutMs);
  socket.on('timeout', () => socket.destroy(new Error('SMTP timeout')));
  let nextReply = createSmtpReader(socket);
  const expect = async (codes, label) => {
    const reply = await nextReply();
    if (!codes.includes(reply.code)) {
      throw new Error('SMTP ' + label + ' failed with ' + reply.code);
    }
    return reply;
  };
  const command = async (line, codes, label) => {
    socket.write(line + '\r\n');
    return expect(codes, label);
  };
  try {
    await new Promise((resolve, reject) => {
      if (options.secure) socket.once('secureConnect', resolve); else socket.once('connect', resolve);
      socket.once('error', reject);
    });
    await expect([220], 'greeting');
    let ehlo = await command('EHLO fitnessanalyzer.local', [250], 'EHLO');
    if (!options.secure && options.starttls !== false) {
      const capabilities = ehlo.lines.join('\n').toUpperCase();
      if (!capabilities.includes('STARTTLS')) throw new Error('SMTP server does not advertise STARTTLS');
      await command('STARTTLS', [220], 'STARTTLS');
      socket.removeAllListeners('data');
      socket.removeAllListeners('error');
      socket.removeAllListeners('close');
      socket.removeAllListeners('timeout');
      socket = tls.connect({ socket, servername: options.host, rejectUnauthorized: true });
      socket.setTimeout(timeoutMs);
      socket.on('timeout', () => socket.destroy(new Error('SMTP timeout')));
      nextReply = createSmtpReader(socket);
      await new Promise((resolve, reject) => {
        socket.once('secureConnect', resolve);
        socket.once('error', reject);
      });
      ehlo = await command('EHLO fitnessanalyzer.local', [250], 'EHLO (TLS)');
    }
    if (options.user) {
      const auth = Buffer.from('\u0000' + options.user + '\u0000' + (options.password || ''), 'utf8').toString('base64');
      await command('AUTH PLAIN ' + auth, [235], 'AUTH');
    }
    await command('MAIL FROM:<' + options.from + '>', [250], 'MAIL FROM');
    await command('RCPT TO:<' + options.to + '>', [250, 251], 'RCPT TO');
    await command('DATA', [354], 'DATA');
    const dotStuffed = message.replace(/\r\n\./g, '\r\n..');
    socket.write(dotStuffed + (dotStuffed.endsWith('\r\n') ? '' : '\r\n') + '.\r\n');
    await expect([250], 'message accepted');
    await command('QUIT', [221], 'QUIT').catch(() => {});
    return { accepted: true };
  } finally {
    socket.destroy();
  }
}

export async function notifyFeedback(smtp, record) {
  if (!smtp || !smtp.host || !smtp.from || !smtp.to) return { status: 'disabled' };
  try {
    const message = buildFeedbackEmail(record, { from: smtp.from, to: smtp.to });
    await smtpSession(smtp, message);
    return { status: 'sent' };
  } catch (error) {
    return { status: 'failed', code: error && error.code ? String(error.code).slice(0, 80) : 'smtp_error' };
  }
}

export async function ensureFeedbackDir(dataDir) {
  await fsp.mkdir(dataDir, { recursive: true, mode: 0o700 });
  try { await fsp.access(dataDir, fs.constants.W_OK); } catch {
    throw new Error('Feedback data directory is not writable: ' + dataDir);
  }
}