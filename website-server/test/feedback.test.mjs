import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import fsp from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import net from 'node:net';
import {
  validateFeedbackBody,
  FeedbackRateLimiter,
  clientKey,
  buildFeedbackRecord,
  appendFeedback,
  buildFeedbackEmail,
  encodedSubject,
  notifyFeedback,
  ensureFeedbackDir,
  FEEDBACK_CATEGORIES
} from '../lib/feedback.mjs';
import { HttpError } from '../lib/http-util.mjs';

function expectHttpError(fn, status, code) {
  try { fn(); } catch (error) {
    assert.ok(error instanceof HttpError, 'expected HttpError');
    assert.equal(error.status, status);
    if (code) assert.equal(error.code, code);
    return;
  }
  assert.fail('expected an HttpError');
}

function decodeEmailBody(message) {
  const split = message.indexOf('\r\n\r\n');
  const body = message.slice(split + 4).replace(/\r\n/g, '');
  return Buffer.from(body, 'base64').toString('utf8');
}

function startFakeSmtp() {
  return new Promise((resolve) => {
    const messages = [];
    const server = net.createServer((socket) => {
      socket.setEncoding('utf8');
      let buffer = '';
      let inData = false;
      let data = '';
      socket.write('220 fake-smtp ready\r\n');
      socket.on('data', (chunk) => {
        buffer += chunk;
        let index;
        while ((index = buffer.indexOf('\r\n')) >= 0) {
          const line = buffer.slice(0, index);
          buffer = buffer.slice(index + 2);
          if (inData) {
            if (line === '.') {
              inData = false;
              messages.push(data);
              data = '';
              socket.write('250 message accepted\r\n');
            } else {
              data += line + '\r\n';
            }
            continue;
          }
          const command = line.split(' ')[0].toUpperCase();
          if (command === 'EHLO') socket.write('250-fake-smtp\r\n250 OK\r\n');
          else if (command === 'DATA') { inData = true; socket.write('354 send data\r\n'); }
          else if (command === 'QUIT') { socket.write('221 bye\r\n'); socket.end(); }
          else socket.write('250 OK\r\n');
        }
      });
    });
    server.listen(0, '127.0.0.1', () => resolve({ server, port: server.address().port, messages }));
  });
}

test('validateFeedbackBody normalizes a minimal valid feedback', () => {
  const value = validateFeedbackBody({
    category: 'BUG',
    message: '  训练记录页在保存后没有刷新。\r\n版本 3.5.0  ', 
    email: '  User@Example.COM ',
    version: ' 3.5.0 ',
    page: ' /feedback ',
    contactAllowed: 'on'
  });
  assert.equal(value.category, 'bug');
  assert.equal(value.message, '训练记录页在保存后没有刷新。\n版本 3.5.0');
  assert.equal(value.email, 'user@example.com');
  assert.equal(value.version, '3.5.0');
  assert.equal(value.page, '/feedback');
  assert.equal(value.contactAllowed, true);
  assert.deepEqual(FEEDBACK_CATEGORIES, ['bug', 'feature', 'data', 'account', 'other']);
});

test('validateFeedbackBody enforces length, category, email and honeypot rules', () => {
  expectHttpError(() => validateFeedbackBody({ category: 'bug', message: '短' }), 400, 'validation_error');
  expectHttpError(() => validateFeedbackBody({ category: 'bug', message: 'x'.repeat(4001) }), 400, 'validation_error');
  expectHttpError(() => validateFeedbackBody({ category: 'nope', message: '1234567890' }), 400, 'validation_error');
  expectHttpError(() => validateFeedbackBody({ category: 'bug', message: '1234567890', email: 'not-an-email' }), 400, 'validation_error');
  expectHttpError(() => validateFeedbackBody({ category: 'bug', message: '1234567890', website: 'bot' }), 400, 'validation_error');
  assert.ok(validateFeedbackBody({ category: 'bug', message: '1234567890' }));
  assert.ok(validateFeedbackBody({ category: 'bug', message: 'x'.repeat(4000) }));
});

test('FeedbackRateLimiter enforces a sliding hourly limit per key', () => {
  let clock = 1_000_000;
  const limiter = new FeedbackRateLimiter({ maxPerHour: 2, now: () => clock });
  assert.equal(limiter.take('a').allowed, true);
  assert.equal(limiter.take('a').allowed, true);
  const blocked = limiter.take('a');
  assert.equal(blocked.allowed, false);
  assert.ok(blocked.retryAfterSeconds >= 3500);
  assert.equal(limiter.take('b').allowed, true);
  clock += 3600 * 1000 + 1;
  assert.equal(limiter.take('a').allowed, true);
});

test('clientKey is deterministic, keyed and never contains the raw address', () => {
  const a = clientKey('203.0.113.7', 'salt');
  assert.equal(a, clientKey('203.0.113.7', 'salt'));
  assert.notEqual(a, clientKey('203.0.113.8', 'salt'));
  assert.notEqual(a, clientKey('203.0.113.7', 'other-salt'));
  assert.equal(a.includes('203.0.113.7'), false);
});

test('appendFeedback appends JSONL records with a private data directory', async () => {
  const root = await fsp.mkdtemp(path.join(os.tmpdir(), 'fa-feedback-'));
  const file = path.join(root, 'nested', 'feedback.jsonl');
  const fields = validateFeedbackBody({ category: 'other', message: '这是一条足够长的反馈内容。' });
  const first = buildFeedbackRecord(fields, { ipHash: 'abc', userAgent: 'test-agent' });
  const second = buildFeedbackRecord(fields, { ipHash: 'def' });
  await appendFeedback(file, first);
  await appendFeedback(file, second);
  const lines = (await fsp.readFile(file, 'utf8')).trim().split('\n').map((line) => JSON.parse(line));
  assert.equal(lines.length, 2);
  assert.equal(lines[0].id, first.id);
  assert.equal(lines[0].ipHash, 'abc');
  assert.equal(lines[1].category, 'other');
  assert.ok(lines[0].receivedAt);
  await ensureFeedbackDir(root);
  await fsp.rm(root, { recursive: true, force: true });
});

test('buildFeedbackEmail encodes the subject and keeps the message readable', () => {
  const fields = validateFeedbackBody({ category: 'bug', message: '保存训练后页面没有刷新。', email: 'user@example.com' });
  const record = buildFeedbackRecord(fields, {});
  const message = buildFeedbackEmail(record, { from: 'fa@example.com', to: 'ops@example.com' });
  assert.match(message, /^From: fa@example\.com\r\nTo: ops@example\.com\r\nSubject: =\?UTF-8\?B\?/);
  assert.match(message, /Content-Transfer-Encoding: base64/);
  assert.match(decodeEmailBody(message), /保存训练后页面没有刷新/);
  assert.equal(encodedSubject('测试').startsWith('=?UTF-8?B?'), true);
});

test('notifyFeedback sends over a real SMTP socket and reports failures without throwing', async () => {
  const { server, port, messages } = await startFakeSmtp();
  const fields = validateFeedbackBody({ category: 'feature', message: '希望增加训练日历导出功能。' });
  const record = buildFeedbackRecord(fields, {});
  const smtp = { host: '127.0.0.1', port, from: 'fa@example.com', to: 'ops@example.com', starttls: false, secure: false, timeoutMs: 2000 };
  const sent = await notifyFeedback(smtp, record);
  assert.equal(sent.status, 'sent');
  await new Promise((resolve) => setTimeout(resolve, 30));
  assert.equal(messages.length, 1);
  const body = decodeEmailBody(messages[0]);
  assert.match(body, /希望增加训练日历导出功能/);
  assert.match(body, new RegExp(record.id));
  await new Promise((resolve) => server.close(resolve));
  const failed = await notifyFeedback(smtp, record);
  assert.equal(failed.status, 'failed');
  const disabled = await notifyFeedback({}, record);
  assert.equal(disabled.status, 'disabled');
});
