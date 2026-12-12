/* FitnessAnalyzer 3.5-B Lite cloud sync engine: BFF transport, unlock, push/pull/ack, conflict retention. */

import {
  SyncCoreError, parseRecoveryCredential, decryptKeyEnvelope, parseKeyEnvelope,
  parseRecordPayload, decryptRecord, decryptScheduleRecord, encryptSessionRecord, deterministicUuid, randomUuid,
  bytesToBase64, base64ToBytes
} from './sync-core.mjs';
import {
  META, getMeta, setMeta, deleteMeta, listOutbox, listConflicts, countOutboxSummary,
  applyPushFailure, applyPushResponse, applySchedule, saveSessionWithOutbox,
  classifySyncFailure, computeBackoff, getPendingAck, isoTime
} from './sync-store.mjs';

export class SyncHttpError extends Error {
  constructor(status, code, message, options = {}) {
    super(message || code || ('HTTP ' + status));
    this.name = 'SyncHttpError';
    this.status = Number(status) || 0;
    this.code = code || (this.status ? 'HTTP_' + this.status : 'NETWORK');
    this.retryAfterMs = options.retryAfterMs || null;
    this.body = options.body || null;
  }
}

function errorCode(payload) {
  if (!payload) return null;
  if (typeof payload.code === 'string') return payload.code;
  if (payload.error && typeof payload.error === 'object' && typeof payload.error.code === 'string') return payload.error.code;
  if (typeof payload.error === 'string') return payload.error;
  return null;
}

function errorMessage(payload, status) {
  if (payload && typeof payload.message === 'string') return payload.message;
  if (payload && payload.error && typeof payload.error.message === 'string') return payload.error.message;
  return 'HTTP ' + status;
}

function parseRetryAfter(value) {
  if (!value) return null;
  const seconds = Number(value);
  if (Number.isFinite(seconds)) return Math.max(0, Math.round(seconds * 1000));
  const date = Date.parse(value);
  if (!Number.isNaN(date)) return Math.max(0, date - Date.now());
  return null;
}

export function createBffTransport(options = {}) {
  const fetchImpl = options.fetchImpl || (typeof fetch === 'function' ? fetch.bind(globalThis) : null);
  if (!fetchImpl) throw new SyncHttpError(0, 'FETCH_UNAVAILABLE', 'fetch 不可用');
  const origin = options.origin || '';
  const credentials = options.credentials || 'same-origin';
  const defaultTimeoutMs = Number(options.timeoutMs) > 0 ? Number(options.timeoutMs) : 20000;
  async function request(method, path, body, requestOptions = {}) {
    const controller = new AbortController();
    const timeoutMs = requestOptions.timeoutMs || defaultTimeoutMs;
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    const headers = { Accept: 'application/json' };
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    try {
      const response = await fetchImpl(origin + path, {
        method, headers, credentials, cache: 'no-store',
        body: body === undefined ? undefined : JSON.stringify(body),
        signal: controller.signal
      });
      const text = await response.text();
      let payload = null;
      if (text) { try { payload = JSON.parse(text); } catch (error) { payload = null; } }
      if (!response.ok) {
        const code = errorCode(payload) || ('HTTP_' + response.status);
        throw new SyncHttpError(response.status, code, errorMessage(payload, response.status), {
          retryAfterMs: parseRetryAfter(response.headers.get('retry-after')), body: payload
        });
      }
      return payload;
    } catch (error) {
      if (error instanceof SyncHttpError) throw error;
      if (error && error.name === 'AbortError') throw new SyncHttpError(0, 'TIMEOUT', '请求超时');
      throw new SyncHttpError(0, 'NETWORK', (error && error.message) || '网络请求失败');
    } finally {
      clearTimeout(timer);
    }
  }
  const workspacePath = (workspaceId) => '/api/sync/workspaces/' + encodeURIComponent(workspaceId);
  return {
    session: () => request('GET', '/api/session'),
    workspaces: () => request('GET', '/api/sync/workspaces'),
    changes: (workspaceId, afterSeq, limit = 100) => request('GET', workspacePath(workspaceId) + '/changes?afterSeq=' + encodeURIComponent(String(afterSeq)) + '&limit=' + encodeURIComponent(String(limit))),
    push: (workspaceId, body) => request('POST', workspacePath(workspaceId) + '/push', body),
    ack: (workspaceId, cursor) => request('POST', workspacePath(workspaceId) + '/ack', { cursor }),
    state: (workspaceId) => request('GET', workspacePath(workspaceId) + '/state'),
    logout: () => request('POST', '/api/logout', {})
  };
}

export function createSyncEngine(options = {}) {
  const adapter = options.adapter;
  const transport = options.transport;
  const now = options.now || (() => Date.now());
  const pullLimit = options.pullLimit || 100;
  const maxPullPages = options.maxPullPages || 5;
  const maxEnvelopePages = options.maxEnvelopePages || 20;
  const batchSize = options.batchSize || 100;
  if (!adapter) throw new Error('SyncEngine 需要 IndexedDB adapter');
  if (!transport) throw new Error('SyncEngine 需要 BFF transport');
  const context = { workspaceId: null, syncKey: null, keyVersion: null };

  function ensureReady() {
    if (!context.workspaceId || !context.syncKey || !context.keyVersion) {
      throw new SyncCoreError('NOT_READY', '同步密钥尚未解锁');
    }
  }

  function setWorkspace(workspaceId) {
    if (!workspaceId) throw new SyncCoreError('INVALID_WORKSPACE', 'workspaceId 不能为空');
    if (context.workspaceId !== workspaceId) {
      context.workspaceId = workspaceId; context.syncKey = null; context.keyVersion = null;
    }
    return workspaceId;
  }

  function setKey(input) {
    if (!input || !input.workspaceId) throw new SyncCoreError('INVALID_ARGUMENT', 'setKey 缺少 workspaceId');
    const syncKey = input.syncKey instanceof Uint8Array ? input.syncKey : new Uint8Array(input.syncKey || []);
    if (syncKey.length !== 32) throw new SyncCoreError('INVALID_ARGUMENT', 'syncKey 必须为 32 字节');
    if (!Number.isInteger(input.keyVersion) || input.keyVersion < 1) throw new SyncCoreError('INVALID_ARGUMENT', 'keyVersion 不合法');
    context.workspaceId = input.workspaceId; context.syncKey = syncKey; context.keyVersion = input.keyVersion;
    return { workspaceId: context.workspaceId, keyVersion: context.keyVersion };
  }

  function restoreKeyFromMeta(meta) {
    if (!meta || !meta.workspaceId || !Number.isInteger(meta.keyVersion)) return false;
    let bytes = meta.bytes || meta.syncKeyBytes || null;
    if (bytes && !(bytes instanceof Uint8Array)) {
      if (Array.isArray(bytes)) bytes = new Uint8Array(bytes);
      else bytes = null;
    }
    if (!bytes && typeof meta.base64 === 'string') bytes = base64ToBytes(meta.base64);
    if (!bytes || bytes.length !== 32) return false;
    context.workspaceId = meta.workspaceId; context.syncKey = bytes; context.keyVersion = meta.keyVersion;
    return true;
  }

  function clearKey() { context.syncKey = null; context.keyVersion = null; }

  async function persistKey(result) {
    const meta = {
      workspaceId: result.workspaceId, keyVersion: result.keyVersion,
      bytes: result.syncKey, base64: bytesToBase64(result.syncKey),
      envelopeId: result.envelopeId || null, updatedAt: isoTime(now())
    };
    await setMeta(adapter, META.SYNC_KEY, meta, now());
    return meta;
  }

  async function scanEnvelopes(workspaceId) {
    let after = 0;
    let pages = 0;
    const found = [];
    while (pages < maxEnvelopePages) {
      const page = await transport.changes(workspaceId, after, 500);
      const records = page && Array.isArray(page.records) ? page.records : [];
      for (const record of records) {
        if (!record || record.entityType !== 'KEY_ENVELOPE' || record.deleted) continue;
        try {
          const envelope = parseKeyEnvelope(record.payload);
          if (envelope.workspaceId === workspaceId) found.push({ record, envelope });
        } catch (error) { /* 忽略无法解析的信封，继续扫描 */ }
      }
      pages += 1;
      const lastSeq = records.length ? Number(records[records.length - 1].serverSeq) : null;
      const nextSeq = Number.isInteger(Number(page && page.nextSeq)) ? Number(page.nextSeq) : lastSeq;
      if (!page || !page.hasMore || nextSeq == null || !Number.isFinite(nextSeq) || nextSeq <= after) break;
      after = nextSeq;
    }
    return found;
  }

  async function unlock(input) {
    const workspaceId = input.workspaceId;
    if (!workspaceId) throw new SyncCoreError('INVALID_WORKSPACE', '请选择工作区');
    let credential;
    if (typeof input.credential === 'string') credential = await parseRecoveryCredential(input.credential);
    else if (input.credential && input.credential.secret) credential = input.credential;
    else throw new SyncCoreError('INVALID_CREDENTIAL', '请输入恢复凭据');
    const candidates = await scanEnvelopes(workspaceId);
    if (!candidates.length) {
      throw new SyncCoreError('NO_ENVELOPE', '云端还没有同步密钥信封，请先在电脑端启用云同步并发布密钥');
    }
    candidates.sort((left, right) => {
      const versionDiff = right.envelope.keyVersion - left.envelope.keyVersion;
      if (versionDiff !== 0) return versionDiff;
      return Number(right.record.serverSeq || 0) - Number(left.record.serverSeq || 0);
    });
    let lastError = null;
    for (const candidate of candidates) {
      try {
        const opened = await decryptKeyEnvelope(candidate.envelope, credential.secret, { expectedWorkspaceId: workspaceId });
        context.workspaceId = workspaceId; context.syncKey = opened.syncKey; context.keyVersion = opened.keyVersion;
        await persistKey(opened);
        const cursor = await getMeta(adapter, META.CURSOR, null);
        if (!cursor || cursor.workspaceId !== workspaceId || !Number.isInteger(cursor.seq)) {
          await setMeta(adapter, META.CURSOR, { workspaceId, seq: 0, updatedAt: isoTime(now()) }, now());
        }
        await setMeta(adapter, META.ENVELOPE, {
          envelopeId: candidate.envelope.envelopeId, workspaceId, keyVersion: opened.keyVersion,
          revision: Number(candidate.record.revision) || null, serverSeq: Number(candidate.record.serverSeq) || null,
          updatedAt: isoTime(now())
        }, now());
        return { workspaceId, keyVersion: opened.keyVersion, envelopeId: candidate.envelope.envelopeId, candidates: candidates.length };
      } catch (error) {
        lastError = error;
        if (error instanceof SyncCoreError && error.code === 'INVALID_CREDENTIAL') continue;
        throw error;
      }
    }
    throw lastError || new SyncCoreError('INVALID_CREDENTIAL', '恢复凭据不正确');
  }

  async function ackPending() {
    const workspaceId = context.workspaceId;
    if (!workspaceId) return { acked: false };
    const pending = await getPendingAck(adapter, workspaceId);
    if (!pending) return { acked: false };
    try {
      await transport.ack(workspaceId, pending.seq);
      await deleteMeta(adapter, META.PENDING_ACK);
      return { acked: true, cursor: pending.seq };
    } catch (error) {
      if (error && (error.status === 401 || error.status === 403)) throw error;
      return { acked: false, error: { status: error.status || 0, code: error.code || 'ACK_FAILED' } };
    }
  }

  async function status() {
    const workspaceId = context.workspaceId;
    const outbox = await countOutboxSummary(adapter, { workspaceId });
    const conflicts = await listConflicts(adapter, { workspaceId });
    const lastSync = await getMeta(adapter, META.LAST_SYNC, null);
    const cursor = await getMeta(adapter, META.CURSOR, null);
    const pendingAck = workspaceId ? await getPendingAck(adapter, workspaceId) : null;
    const keyMeta = await getMeta(adapter, META.SYNC_KEY, null);
    return {
      workspaceId, keyVersion: context.keyVersion, ready: !!(context.workspaceId && context.syncKey && context.keyVersion),
      keyStored: !!(keyMeta && keyMeta.workspaceId === workspaceId),
      outbox, conflicts: conflicts.length, conflictRows: conflicts,
      cursor: cursor && cursor.workspaceId === workspaceId ? Number(cursor.seq) || 0 : 0,
      pendingAck: !!pendingAck, lastSync, online: typeof navigator === 'undefined' ? null : !!navigator.onLine
    };
  }

  async function enqueueSession(input) {
    ensureReady();
    if (!input || !input.session || !input.outbox) throw new SyncCoreError('INVALID_ARGUMENT', '缺少 session/outbox');
    const workspaceId = input.outbox.workspaceId || context.workspaceId;
    if (workspaceId !== context.workspaceId) throw new SyncCoreError('WORKSPACE_MISMATCH', '训练记录不属于当前工作区');
    return saveSessionWithOutbox(adapter, {
      session: Object.assign({}, input.session, { workspaceId: context.workspaceId }),
      outbox: Object.assign({}, input.outbox, { workspaceId: context.workspaceId }),
      draftId: input.draftId
    });
  }

  /** 离线新增：SESSION 明文 -> 密文 outbox + sessions 同一 IndexedDB 事务（receiptId 幂等）。 */
  async function enqueueSessionFromPlaintext(input) {
    ensureReady();
    if (!input || !input.session) throw new SyncCoreError('INVALID_ARGUMENT', '缺少 session');
    const session = input.session;
    const receiptId = input.receiptId || randomUuid();
    const encrypted = await encryptSessionRecord({
      syncKey: context.syncKey, workspaceId: context.workspaceId, keyVersion: context.keyVersion, session
    });
    const timestamp = isoTime(now());
    const outbox = {
      id: receiptId, receiptId, workspaceId: context.workspaceId, entityType: 'SESSION',
      entityId: session.sessionUuid, revision: 1, deleted: false,
      payload: encrypted.payload, payloadSha256: encrypted.sha256, plaintextText: encrypted.plaintextText,
      serverSeq: null, attempts: 0, nextRetryAt: 0, lastError: null, state: 'PENDING',
      createdAt: timestamp, clientCreatedAt: timestamp
    };
    const stored = await saveSessionWithOutbox(adapter, {
      session: Object.assign({}, session, {
        id: session.sessionUuid, workspaceId: context.workspaceId, syncState: 'PENDING', synced: false
      }),
      outbox, draftId: input.draftId
    });
    return { receiptId, session: stored.session, outbox: stored.outbox };
  }

  async function ensureDeviceId() {
    let deviceId = await getMeta(adapter, META.DEVICE_ID, null);
    if (typeof deviceId !== 'string' || !deviceId) {
      deviceId = randomUuid();
      await setMeta(adapter, META.DEVICE_ID, deviceId, now());
    }
    return deviceId;
  }

  async function applyRecord(record, summary) {
    if (!record || !record.entityType || record.entityId == null) {
      throw new SyncCoreError('INVALID_RECORD', '拉取记录缺少 entityType/entityId');
    }
    const type = record.entityType;
    if (type === 'KEY_ENVELOPE') {
      const envelope = parseKeyEnvelope(record.payload);
      if (envelope.keyVersion > context.keyVersion) {
        throw new SyncCoreError('NEEDS_UNLOCK', '同步密钥已轮换，请重新输入恢复凭据');
      }
      if (envelope.keyVersion === context.keyVersion) {
        const previous = await getMeta(adapter, META.ENVELOPE, null);
        const previousVersion = previous && Number(previous.keyVersion) ? Number(previous.keyVersion) : 0;
        const previousRevision = previous && Number(previous.revision) ? Number(previous.revision) : 0;
        const revision = Number(record.revision) || 0;
        if (envelope.keyVersion > previousVersion || (envelope.keyVersion === previousVersion && revision >= previousRevision)) {
          await setMeta(adapter, META.ENVELOPE, {
            envelopeId: envelope.envelopeId, workspaceId: context.workspaceId, keyVersion: envelope.keyVersion,
            revision, serverSeq: Number(record.serverSeq) || null, updatedAt: isoTime(now())
          }, now());
        }
      }
      summary.envelopes += 1;
      return 'key-envelope';
    }
    if (type === 'SCHEDULE') {
      let parsed;
      try { parsed = parseRecordPayload(record.payload); } catch (error) {
        throw new SyncCoreError('INVALID_RECORD', 'SCHEDULE payload 不合法', error);
      }
      if (parsed.keyVersion !== context.keyVersion) {
        throw new SyncCoreError('NEEDS_UNLOCK', '同步密钥已轮换，请重新输入恢复凭据');
      }
      const decrypted = await decryptScheduleRecord(record.payload, {
        syncKey: context.syncKey, workspaceId: context.workspaceId,
        entityId: record.entityId, revision: Number(record.revision)
      });
      const result = await applySchedule(adapter, {
        workspaceId: context.workspaceId, record, schedule: decrypted.json,
        payloadSha256: record.sha256 || decrypted.sha256, now: now()
      });
      if (result.outcome === 'applied') { summary.schedules += 1; summary.applied += 1; }
      else if (result.outcome === 'duplicate') { summary.duplicates += 1; summary.applied += 1; }
      else if (result.outcome === 'conflict') {
        summary.conflicts += 1; summary.applied += 1;
        if (result.conflict) summary.conflictRows.push(result.conflict);
      } else { summary.ignored += 1; }
      return result.outcome;
    }
    if (type === 'SESSION') {
      try {
        const parsed = parseRecordPayload(record.payload);
        if (parsed.keyVersion !== context.keyVersion) {
          throw new SyncCoreError('NEEDS_UNLOCK', '同步密钥已轮换，请重新输入恢复凭据');
        }
      } catch (error) {
        if (error instanceof SyncCoreError && error.code === 'NEEDS_UNLOCK') throw error;
      }
      summary.ignored += 1;
      return 'ignored-session';
    }
    if (type === 'SYNC_CONFLICT') {
      try {
        const parsed = parseRecordPayload(record.payload);
        if (parsed.keyVersion !== context.keyVersion) {
          throw new SyncCoreError('NEEDS_UNLOCK', '同步密钥已轮换，请重新输入恢复凭据');
        }
        await decryptRecord(record.payload, {
          syncKey: context.syncKey, workspaceId: context.workspaceId,
          entityType: 'SYNC_CONFLICT', entityId: record.entityId, revision: Number(record.revision)
        });
        summary.conflicts += 1;
      } catch (error) {
        if (error instanceof SyncCoreError && error.code === 'NEEDS_UNLOCK') throw error;
        summary.ignored += 1;
      }
      return 'sync-conflict';
    }
    summary.ignored += 1;
    return 'ignored-unknown';
  }

  async function pushPending(input = {}) {
    ensureReady();
    const manual = !!input.manual;
    const timestamp = now();
    const rows = await listOutbox(adapter, { workspaceId: context.workspaceId });
    const selected = rows.filter((item) => {
      if (!item || item.state === 'SYNCED' || item.state === 'CONFLICT') return false;
      if (item.state === 'FAILED' && !manual) return false;
      if (!manual && Number(item.nextRetryAt || 0) > timestamp) return false;
      return true;
    }).sort((left, right) => {
      return String(left.createdAt || '').localeCompare(String(right.createdAt || '')) || String(left.id).localeCompare(String(right.id));
    }).slice(0, batchSize);
    const emptySummary = { accepted: 0, duplicates: 0, conflicts: 0, missing: 0, synced: 0 };
    if (!selected.length) return { items: 0, batchReceiptId: null, summary: emptySummary };
    const deviceId = await ensureDeviceId();
    const receiptIds = selected.map((item) => item.receiptId || item.id);
    const batchReceiptId = await deterministicUuid('FA-SYNC-BATCH/1|' + context.workspaceId + '|' + receiptIds.join('|'));
    const body = {
      receiptId: batchReceiptId,
      deviceId,
      records: selected.map((item) => ({
        entityType: item.entityType || 'SESSION',
        entityId: item.entityId || item.id,
        revision: item.revision == null ? 1 : Number(item.revision),
        deleted: !!item.deleted,
        clientCreatedAt: item.clientCreatedAt || item.createdAt || isoTime(timestamp),
        payload: item.payload
      }))
    };
    try {
      const response = await transport.push(context.workspaceId, body);
      const summary = await applyPushResponse(adapter, selected, response || {}, timestamp);
      return { items: selected.length, batchReceiptId, summary, response };
    } catch (error) {
      const attempts = Math.max(1, ...selected.map((item) => (Number(item.attempts) || 0) + 1));
      const failure = classifySyncFailure({
        status: error && error.status, code: error && error.code,
        retryAfterMs: error && error.retryAfterMs, attempts
      });
      const updated = await applyPushFailure(adapter, selected, failure, timestamp);
      await setMeta(adapter, META.LAST_ERROR, { at: isoTime(timestamp), code: failure.code, state: failure.state }, timestamp);
      return {
        items: selected.length, batchReceiptId, error: failure, updated,
        fatal: failure.state === 'RETRY' || !!failure.authRequired || !!failure.syncDisabled
      };
    }
  }

  async function pullChanges(input = {}) {
    ensureReady();
    const maxPages = Number(input.maxPages) || maxPullPages;
    const summary = {
      pages: 0, records: 0, applied: 0, schedules: 0, duplicates: 0, conflicts: 0,
      ignored: 0, envelopes: 0, conflictRows: [], cursor: 0, acked: false, ackError: null
    };
    try { await ackPending(); } catch (error) { if (error && (error.status === 401 || error.status === 403)) throw error; }
    const cursorMeta = await getMeta(adapter, META.CURSOR, null);
    let cursor = cursorMeta && cursorMeta.workspaceId === context.workspaceId && Number.isInteger(cursorMeta.seq) ? cursorMeta.seq : 0;
    summary.cursor = cursor;
    let pages = 0;
    let guard = 0;
    while (pages < maxPages) {
      const page = await transport.changes(context.workspaceId, cursor, pullLimit);
      const records = page && Array.isArray(page.records) ? page.records : [];
      summary.records += records.length;
      for (const record of records) {
        await applyRecord(record, summary);
      }
      const lastSeq = records.length ? Number(records[records.length - 1].serverSeq) : null;
      let nextSeq = Number.isInteger(Number(page && page.nextSeq)) ? Number(page.nextSeq) : lastSeq;
      if (nextSeq == null || !Number.isFinite(nextSeq) || nextSeq < cursor) nextSeq = cursor;
      const advanced = nextSeq > cursor;
      cursor = nextSeq;
      summary.cursor = cursor;
      await setMeta(adapter, META.CURSOR, { workspaceId: context.workspaceId, seq: cursor, updatedAt: isoTime(now()) }, now());
      if (records.length > 0) {
        try {
          await transport.ack(context.workspaceId, cursor);
          summary.acked = true;
          await deleteMeta(adapter, META.PENDING_ACK);
        } catch (error) {
          await setMeta(adapter, META.PENDING_ACK, { workspaceId: context.workspaceId, seq: cursor, updatedAt: isoTime(now()) }, now());
          if (error && (error.status === 401 || error.status === 403)) throw error;
          summary.ackError = { status: (error && error.status) || 0, code: (error && error.code) || 'ACK_FAILED' };
        }
      }
      pages += 1;
      summary.pages = pages;
      if (!page || !page.hasMore) break;
      if (advanced) guard = 0; else guard += 1;
      if (guard > 2) break;
    }
    return summary;
  }

  async function syncNow(input = {}) {
    ensureReady();
    const manual = !!input.manual;
    const summary = {
      workspaceId: context.workspaceId, at: isoTime(now()), push: null, pull: null,
      conflicts: 0, authRequired: false, syncDisabled: false, offline: false, ack: null
    };
    try { summary.ack = await ackPending(); } catch (error) {
      if (error && (error.status === 401 || error.status === 403)) throw error;
      summary.ack = { acked: false };
    }
    const push = await pushPending({ manual });
    summary.push = push;
    if (push.error) {
      if (push.error.authRequired) summary.authRequired = true;
      if (push.error.syncDisabled) summary.syncDisabled = true;
      if (push.error.state === 'RETRY' && (push.error.code === 'NETWORK' || push.error.code === 'TIMEOUT')) summary.offline = true;
      if (push.fatal) {
        await setMeta(adapter, META.LAST_SYNC, { at: summary.at, workspaceId: context.workspaceId, cursor: null, error: push.error.code }, now());
        return summary;
      }
    }
    const pull = await pullChanges({ maxPages: input.maxPages });
    summary.pull = pull;
    summary.conflicts = pull.conflicts;
    await setMeta(adapter, META.LAST_SYNC, {
      at: isoTime(now()), workspaceId: context.workspaceId, cursor: pull.cursor,
      pushed: push.summary ? push.summary.synced : 0, pulled: pull.records, conflicts: pull.conflicts
    }, now());
    try { await deleteMeta(adapter, META.LAST_ERROR); } catch (ignored) { /* 清理旧错误 */ }
    return summary;
  }

  return {
    setWorkspace, setKey, restoreKeyFromMeta, clearKey, unlock, scanEnvelopes,
    ackPending, status, enqueueSession, enqueueSessionFromPlaintext, ensureDeviceId,
    pushPending, pullChanges, syncNow,
    get workspaceId() { return context.workspaceId; },
    get keyVersion() { return context.keyVersion; },
    get ready() { return !!(context.workspaceId && context.syncKey && context.keyVersion); }
  };
}