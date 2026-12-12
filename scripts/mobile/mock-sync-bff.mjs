/* FitnessAnalyzer 3.5-B Lite：零依赖 Mock BFF + Cloud Server（仅测试/本地演示，绝不用于生产）。
 * - 静态托管 /app/ 与 /mobile/（.mjs 按 text/javascript 返回，便于浏览器 ES module）
 * - /api/session、/api/sync/workspaces、changes/push/ack/state、logout
 * - 用 sync-core.mjs 生成真实密文记录（KEY_ENVELOPE / SCHEDULE），服务端只存密文
 * - 语义对齐 docs/3.5-B_Lite_同步契约.md §4/§5：receipt 幂等、同 revision 不同内容双方保留、ack 单调
 */
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import * as core from '../../src/resources/mobile/sync-core.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const MOBILE_DIR = path.resolve(here, '../../src/resources/mobile');

export const DEMO_WORKSPACE_ID = '11111111-2222-3333-4444-555555555555';
export const DEMO_KEY_VERSION = 1;
export function demoWmk() { const bytes = new Uint8Array(32); for (let index = 0; index < 32; index += 1) bytes[index] = index; return bytes; }
export function demoCredentialSecret() { const bytes = new Uint8Array(16); for (let index = 0; index < 16; index += 1) bytes[index] = index; return bytes; }

const MIME = {
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8',
  '.json': 'application/json; charset=utf-8', '.webmanifest': 'application/manifest+json; charset=utf-8',
  '.svg': 'image/svg+xml', '.png': 'image/png', '.ico': 'image/x-icon', '.map': 'application/json; charset=utf-8'
};

export function localDateText(date = new Date()) {
  const year = date.getFullYear();
  const month = String(date.getMonth() + 1).padStart(2, '0');
  const day = String(date.getDate()).padStart(2, '0');
  return year + '-' + month + '-' + day;
}

function nextServerSeq(state) { state.serverMaxSeq += 1; return state.serverMaxSeq; }

function nowIso() { return new Date().toISOString(); }

function readBody(req, limit = 1024 * 1024) {
  return new Promise((resolve, reject) => {
    let size = 0;
    const chunks = [];
    req.on('data', (chunk) => {
      size += chunk.length;
      if (size > limit) { reject(Object.assign(new Error('payload too large'), { statusCode: 413 })); req.destroy(); return; }
      chunks.push(chunk);
    });
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
    req.on('error', reject);
  });
}

function sendJson(res, status, payload, extraHeaders = {}) {
  const body = JSON.stringify(payload);
  res.writeHead(status, Object.assign({
    'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store',
    'Content-Length': Buffer.byteLength(body)
  }, extraHeaders));
  res.end(body);
}

export async function startMockSyncBff(options = {}) {
  const workspaceId = options.workspaceId || DEMO_WORKSPACE_ID;
  const keyVersion = options.keyVersion || DEMO_KEY_VERSION;
  const wmk = options.wmk || demoWmk();
  const credentialSecret = options.credentialSecret || demoCredentialSecret();
  const syncKey = await core.deriveSyncKey(wmk, workspaceId, keyVersion);
  const state = {
    workspace: { id: workspaceId, name: options.workspaceName || '演示工作区', role: 'OWNER' },
    session: options.loggedIn === false ? { authenticated: false } : {
      authenticated: true,
      account: { email: 'demo@example.test', name: '演示账号', preferredUsername: 'demo' }
    },
    syncEnabled: options.syncEnabled !== false,
    records: [],
    serverMaxSeq: 0,
    receipts: new Map(),
    device: { deviceId: 'mock-bff-device', lastAckSeq: 0, lastSyncAt: null },
    time: 0,
    requests: [],
    staticRequests: [],
    pushRequests: [],
    ackRequests: [],
    keyVersion
  };

  async function addRecord(input) {
    const payload = String(input.payload);
    const row = {
      serverSeq: 0, entityType: input.entityType, entityId: String(input.entityId),
      revision: Number(input.revision), deleted: !!input.deleted,
      originDeviceId: input.originDeviceId || state.device.deviceId,
      clientCreatedAt: input.clientCreatedAt || nowIso(),
      payload, sha256: await core.sha256Hex(payload), storedAt: nowIso()
    };
    row.serverSeq = nextServerSeq(state);
    state.records.push(row);
    return row;
  }

  async function seedKeyEnvelope(input = {}) {
    const envelope = await core.encryptKeyEnvelope({
      syncKey, credentialSecret, workspaceId, keyVersion,
      envelopeId: input.envelopeId || 'demo-envelope-' + keyVersion
    });
    return addRecord({
      entityType: 'KEY_ENVELOPE', entityId: 'sync-key-v' + keyVersion, revision: 1,
      payload: JSON.stringify(envelope), originDeviceId: 'desktop-demo'
    });
  }

  async function seedSchedule(input = {}) {
    const workoutId = input.workoutId || '22222222-3333-4444-5555-666666666666';
    const date = input.scheduledDate || localDateText();
    const revision = Number(input.revision || 3);
    const schedule = {
      format: core.SCHEDULE_FORMAT,
      workoutId,
      planName: input.planName || 'Push A',
      planVersionId: input.planVersionId || 'plan-version-1',
      revision,
      scheduledDate: date,
      name: input.name || 'Push A',
      focus: input.focus || 'Chest',
      status: input.status || 'PLANNED',
      publishedAt: input.publishedAt || '2026-12-06T12:00:00Z',
      deleted: !!input.deleted,
      exercises: input.exercises || [
        { exerciseId: 1, name: 'Bench Press', plannedSets: 3, repsMin: 6, repsMax: 10, sets: [
          { setIndex: 0, weightKg: 60, reps: 8, warmup: false, restSeconds: 90 },
          { setIndex: 1, weightKg: 62.5, reps: 8, warmup: false, restSeconds: 90 }
        ] }
      ]
    };
    if (Array.isArray(input.candidates)) schedule.candidates = input.candidates;
    const encrypted = await core.encryptRecord({
      syncKey, workspaceId, entityType: 'SCHEDULE', entityId: workoutId,
      revision, keyVersion, plaintextText: core.canonicalJson(schedule)
    });
    return addRecord({
      entityType: 'SCHEDULE', entityId: workoutId, revision, payload: encrypted.payload,
      deleted: !!input.deleted, originDeviceId: 'desktop-demo',
      clientCreatedAt: schedule.publishedAt
    });
  }

  function resetSession(authenticated) {
    state.session = authenticated === false ? { authenticated: false } : {
      authenticated: true,
      account: { email: 'demo@example.test', name: '演示账号', preferredUsername: 'demo' }
    };
  }

  async function serveStatic(req, res, pathname) {
    let relative;
    if (pathname === '/app' || pathname === '/app/') relative = 'index.html';
    else if (pathname.startsWith('/app/')) relative = pathname.slice('/app/'.length);
    else if (pathname === '/mobile' || pathname === '/mobile/') relative = 'index.html';
    else if (pathname.startsWith('/mobile/')) relative = pathname.slice('/mobile/'.length);
    else { sendJson(res, 404, { code: 'NOT_FOUND' }); return; }
    if (relative.includes('..') || relative.includes('\\')) { sendJson(res, 404, { code: 'NOT_FOUND' }); return; }
    if (!path.extname(relative)) relative = 'index.html';
    const filePath = path.join(MOBILE_DIR, relative);
    if (!filePath.startsWith(MOBILE_DIR)) { sendJson(res, 404, { code: 'NOT_FOUND' }); return; }
    state.staticRequests.push(pathname);
    try {
      const data = await readFile(filePath);
      const type = MIME[path.extname(filePath).toLowerCase()] || 'application/octet-stream';
      const headers = {
        'Content-Type': type, 'Cache-Control': 'no-cache', 'Content-Length': data.length,
        'Service-Worker-Allowed': pathname.startsWith('/app/') ? '/app/' : '/mobile/'
      };
      res.writeHead(200, headers); res.end(data);
    } catch (error) {
      if (error.code === 'ENOENT') sendJson(res, 404, { code: 'NOT_FOUND' }); else sendJson(res, 500, { code: 'STATIC_FAILED' });
    }
  }

  function requireSession(res) {
    if (!state.session.authenticated) { sendJson(res, 401, { code: 'not_authenticated', message: '未登录' }); return false; }
    return true;
  }
  function requireSync(res) {
    if (!state.syncEnabled) { sendJson(res, 403, { code: 'sync_not_enabled', message: '同步功能未开放' }); return false; }
    return true;
  }
  function workspaceAllowed(res, workspaceIdParam) {
    if (workspaceIdParam !== workspaceId) { sendJson(res, 403, { code: 'workspace_forbidden', message: '工作区无权访问' }); return false; }
    return true;
  }

  async function handlePush(res, bodyRaw) {
    if (!requireSession(res) || !requireSync(res)) return;
    let body;
    try { body = JSON.parse(bodyRaw || '{}'); } catch (error) { sendJson(res, 400, { code: 'invalid_record', message: 'JSON 不合法' }); return; }
    const receiptId = String(body.receiptId || '');
    if (!core.isUuid(receiptId)) { sendJson(res, 400, { code: 'invalid_record', message: 'receiptId 必须是 UUID' }); return; }
    const requestHash = await core.sha256Hex(bodyRaw);
    const previous = state.receipts.get(receiptId);
    if (previous) {
      if (previous.requestHash !== requestHash) { sendJson(res, 409, { code: 'receipt_mismatch', message: 'receiptId 已被不同请求使用' }); return; }
      sendJson(res, 200, previous.response); return;
    }
    if (typeof body.deviceId !== 'string' || !body.deviceId) { sendJson(res, 403, { code: 'device_mismatch', message: 'deviceId 缺失' }); return; }
    if (!Array.isArray(body.records) || body.records.length === 0 || body.records.length > 100) {
      sendJson(res, 400, { code: 'too_many_records', message: '单批记录数必须为 1..100' }); return;
    }
    const responseRecords = [];
    let accepted = 0; let duplicates = 0; let conflicts = 0;
    for (let index = 0; index < body.records.length; index += 1) {
      const record = body.records[index] || {};
      const entityType = String(record.entityType || '');
      const entityId = String(record.entityId || '');
      const revision = Number(record.revision);
      if (core.ENTITY_TYPES.indexOf(entityType) < 0 || !entityId || !Number.isInteger(revision)) {
        sendJson(res, 400, { code: 'invalid_record', message: '记录字段不合法' }); return;
      }
      const payload = String(record.payload || '');
      if (!payload || payload.length > core.MAX_PAYLOAD_CHARS) {
        sendJson(res, 400, { code: 'payload_too_large', message: 'payload 超限' }); return;
      }
      const sha256 = await core.sha256Hex(payload);
      const same = state.records.find((row) => row.entityType === entityType && row.entityId === entityId
        && row.revision === revision && row.sha256 === sha256);
      if (same) {
        duplicates += 1;
        responseRecords.push({ index, entityType, entityId, revision, serverSeq: same.serverSeq, outcome: 'DUPLICATE', sha256 });
        continue;
      }
      const sameRevision = state.records.some((row) => row.entityType === entityType && row.entityId === entityId && row.revision === revision);
      const row = await addRecord({
        entityType, entityId, revision, payload, deleted: !!record.deleted,
        originDeviceId: body.deviceId, clientCreatedAt: record.clientCreatedAt
      });
      responseRecords.push({ index, entityType, entityId, revision, serverSeq: row.serverSeq, outcome: sameRevision ? 'CONFLICT' : 'STORED', sha256 });
      if (sameRevision) conflicts += 1; else accepted += 1;
    }
    state.device.lastSyncAt = nowIso();
    const response = {
      receiptId, accepted, duplicates, conflicts, serverMaxSeq: state.serverMaxSeq,
      records: responseRecords
    };
    state.receipts.set(receiptId, { requestHash, response });
    state.pushRequests.push(body);
    sendJson(res, 200, response);
  }

  async function route(req, res) {
    const method = req.method || 'GET';
    const url = new URL(req.url || '/', 'http://127.0.0.1');
    const pathname = url.pathname;
    state.requests.push({ method, path: pathname, query: Object.fromEntries(url.searchParams) });
    if (method === 'GET' || method === 'HEAD') {
      if (pathname === '/app' || pathname.startsWith('/app/') || pathname === '/mobile' || pathname.startsWith('/mobile/')) {
        await serveStatic(req, res, pathname); return;
      }
      if (pathname === '/api/session') {
        sendJson(res, 200, state.session); return;
      }
      if (pathname === '/api/sync/workspaces') {
        if (!requireSession(res)) return;
        sendJson(res, 200, { workspaces: [state.workspace] }); return;
      }
      const changesMatch = pathname.match(/^\/api\/sync\/workspaces\/([0-9a-fA-F-]{36})\/changes$/);
      if (changesMatch) {
        if (!requireSession(res) || !requireSync(res) || !workspaceAllowed(res, changesMatch[1])) return;
        const afterRaw = Number(url.searchParams.get('afterSeq') || '0');
        const limit = Math.max(1, Math.min(500, Number(url.searchParams.get('limit') || '100') || 100));
        if (!Number.isInteger(afterRaw) || afterRaw < 0) { sendJson(res, 400, { code: 'invalid_cursor', message: 'afterSeq 不合法' }); return; }
        const all = state.records.filter((row) => row.serverSeq > afterRaw).sort((a, b) => a.serverSeq - b.serverSeq);
        const page = all.slice(0, limit);
        const nextSeq = page.length ? page[page.length - 1].serverSeq : afterRaw;
        sendJson(res, 200, {
          records: page, nextSeq, hasMore: all.length > page.length, serverMaxSeq: state.serverMaxSeq
        });
        return;
      }
      const stateMatch = pathname.match(/^\/api\/sync\/workspaces\/([0-9a-fA-F-]{36})\/state$/);
      if (stateMatch) {
        if (!requireSession(res) || !requireSync(res) || !workspaceAllowed(res, stateMatch[1])) return;
        sendJson(res, 200, {
          deviceId: state.device.deviceId, lastAckSeq: state.device.lastAckSeq,
          lastSyncAt: state.device.lastSyncAt, serverMaxSeq: state.serverMaxSeq
        });
        return;
      }
      sendJson(res, 404, { code: 'NOT_FOUND' }); return;
    }
    if (method === 'POST') {
      const bodyRaw = await readBody(req).catch(() => null);
      if (bodyRaw === null) { sendJson(res, 413, { code: 'payload_too_large' }); return; }
      if (pathname === '/api/logout') { state.session = { authenticated: false }; sendJson(res, 200, { ok: true }); return; }
      const pushMatch = pathname.match(/^\/api\/sync\/workspaces\/([0-9a-fA-F-]{36})\/push$/);
      if (pushMatch) {
        if (!requireSession(res) || !requireSync(res) || !workspaceAllowed(res, pushMatch[1])) return;
        await handlePush(res, bodyRaw); return;
      }
      const ackMatch = pathname.match(/^\/api\/sync\/workspaces\/([0-9a-fA-F-]{36})\/ack$/);
      if (ackMatch) {
        if (!requireSession(res) || !requireSync(res) || !workspaceAllowed(res, ackMatch[1])) return;
        let body;
        try { body = JSON.parse(bodyRaw || '{}'); } catch (error) { sendJson(res, 400, { code: 'invalid_cursor' }); return; }
        const cursor = Number(body.cursor);
        state.ackRequests.push(cursor);
        if (!Number.isInteger(cursor) || cursor < 0 || cursor > state.serverMaxSeq || cursor < state.device.lastAckSeq) {
          sendJson(res, 400, { code: 'invalid_cursor', message: 'cursor 必须单调且不超过 serverMaxSeq' }); return;
        }
        state.device.lastAckSeq = cursor;
        state.device.lastSyncAt = nowIso();
        sendJson(res, 200, { acknowledgedCursor: cursor, lastSyncAt: state.device.lastSyncAt });
        return;
      }
      sendJson(res, 404, { code: 'NOT_FOUND' }); return;
    }
    sendJson(res, 405, { code: 'method_not_allowed' });
  }

  const server = createServer((req, res) => {
    route(req, res).catch((error) => {
      if (!res.headersSent) sendJson(res, 500, { code: 'mock_internal_error', message: String(error && error.message || error) });
      else res.end();
    });
  });
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(options.port == null ? 0 : options.port, '127.0.0.1', resolve);
  });
  const port = server.address().port;
  const api = {
    url: 'http://127.0.0.1:' + port,
    port, server, state, syncKey, workspaceId, keyVersion, credentialSecret,
    credentialDisplay: await core.formatRecoveryCredential(credentialSecret),
    addRecord, seedKeyEnvelope, seedSchedule, resetSession,
    close: () => new Promise((resolve) => server.close(resolve))
  };
  return api;
}

const isMain = process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isMain) {
  const port = Number(process.env.MOCK_SYNC_PORT || process.argv[2] || '8787');
  const bff = await startMockSyncBff({ port });
  await bff.seedKeyEnvelope();
  await bff.seedSchedule({ scheduledDate: localDateText() });
  console.log('mock sync bff: ' + bff.url + '/app/');
  console.log('workspace: ' + bff.workspaceId + ' keyVersion: ' + bff.keyVersion);
  console.log('credential: ' + bff.credentialDisplay);
}
