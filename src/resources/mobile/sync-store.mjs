/* FitnessAnalyzer 3.5-B Lite PWA IndexedDB v2 + outbox/cursor/conflict repository. No DOM deps; memory adapter enables Node tests. */

export const DB_NAME = 'fitness-analyzer-mobile';
export const DB_VERSION = 2;
export const STORES = Object.freeze({
  DRAFTS: 'drafts', SESSIONS: 'sessions', OUTBOX: 'outbox',
  SCHEDULES: 'schedules', META: 'meta', CONFLICTS: 'conflicts'
});
export const ALL_STORES = Object.freeze(['drafts', 'sessions', 'outbox', 'schedules', 'meta', 'conflicts']);
export const KEY_PATHS = Object.freeze({
  drafts: 'id', sessions: 'id', outbox: 'id', schedules: 'workoutId', meta: 'key', conflicts: 'id'
});
export const META = Object.freeze({
  ACCOUNT: 'account', WORKSPACE: 'workspace', SYNC_KEY: 'syncKey', CURSOR: 'cursor',
  PENDING_ACK: 'pendingAck', DEVICE_ID: 'deviceId', LAST_SYNC: 'lastSync',
  ENVELOPE: 'envelope', LAST_ERROR: 'lastError'
});

function isoTime(now) { return new Date(now).toISOString(); }

function existingStoreNames(db) {
  const names = new Set();
  const list = db.objectStoreNames;
  for (let index = 0; index < list.length; index += 1) names.add(list.item(index));
  return names;
}

export function applySchemaUpgrade(db, oldVersion) {
  const existing = existingStoreNames(db);
  const created = [];
  for (const name of ALL_STORES) {
    if (existing.has(name)) continue;
    db.createObjectStore(name, { keyPath: KEY_PATHS[name] });
    created.push(name);
  }
  return { oldVersion: Number(oldVersion) || 0, created };
}

export function openDatabase(factory, name = DB_NAME) {
  const idb = factory || globalThis.indexedDB;
  if (!idb) return Promise.reject(new Error('IndexedDB 不可用'));
  return new Promise((resolve, reject) => {
    const request = idb.open(name, DB_VERSION);
    request.onupgradeneeded = (event) => { applySchemaUpgrade(request.result, event.oldVersion); };
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error || new Error('IndexedDB 打开失败'));
    request.onblocked = () => reject(new Error('IndexedDB 升级被其他页面阻塞'));
  });
}

function wrapRequest(request) {
  return new Promise((resolve, reject) => {
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error || new Error('IndexedDB 请求失败'));
  });
}

function transactionView(tx) {
  return {
    get(store, key) { return wrapRequest(tx.objectStore(store).get(key)); },
    getAll(store) { return wrapRequest(tx.objectStore(store).getAll()); },
    count(store) { return wrapRequest(tx.objectStore(store).count()); },
    put(store, value, key) {
      const objectStore = tx.objectStore(store);
      return wrapRequest(key === undefined ? objectStore.put(value) : objectStore.put(value, key));
    },
    delete(store, key) { return wrapRequest(tx.objectStore(store).delete(key)); },
    clear(store) { return wrapRequest(tx.objectStore(store).clear()); }
  };
}

export function createIdbAdapter(options = {}) {
  const factory = options.factory || globalThis.indexedDB;
  const name = options.name || DB_NAME;
  let databasePromise = null;
  const getDatabase = () => {
    if (!databasePromise) databasePromise = openDatabase(factory, name);
    return databasePromise;
  };
  async function transaction(storeNames, mode, action) {
    const db = await getDatabase();
    return new Promise((resolve, reject) => {
      let tx;
      try { tx = db.transaction(storeNames, mode); } catch (error) { reject(error); return; }
      let settled = false;
      let result;
      const fail = (error) => {
        if (settled) return;
        settled = true;
        reject(error || new Error('IndexedDB 事务失败'));
      };
      tx.oncomplete = () => { if (settled) return; settled = true; resolve(result); };
      tx.onerror = () => fail(tx.error || new Error('IndexedDB 事务失败'));
      tx.onabort = () => fail(tx.error || new Error('IndexedDB 事务已中止'));
      Promise.resolve().then(() => action(transactionView(tx))).then((value) => { result = value; }, (error) => {
        try { tx.abort(); } catch (ignored) { /* already finished */ }
        fail(error);
      });
    });
  }
  return {
    name, version: DB_VERSION,
    get(store, key) { return transaction([store], 'readonly', (tx) => tx.get(store, key)); },
    getAll(store) { return transaction([store], 'readonly', (tx) => tx.getAll(store)); },
    count(store) { return transaction([store], 'readonly', (tx) => tx.count(store)); },
    put(store, value, key) { return transaction([store], 'readwrite', (tx) => tx.put(store, value, key)); },
    delete(store, key) { return transaction([store], 'readwrite', (tx) => tx.delete(store, key)); },
    clear(store) { return transaction([store], 'readwrite', (tx) => tx.clear(store)); },
    transaction,
    close() { if (databasePromise) { databasePromise.then((db) => { try { db.close(); } catch (ignored) {} }); databasePromise = null; } }
  };
}

function cloneValue(value) {
  if (typeof structuredClone === 'function') return structuredClone(value);
  return JSON.parse(JSON.stringify(value));
}

export function createMemoryAdapter(seed = {}) {
  const stores = Object.create(null);
  for (const name of ALL_STORES) stores[name] = new Map();
  for (const name of Object.keys(seed)) {
    if (!stores[name]) continue;
    for (const row of seed[name]) {
      const key = row[KEY_PATHS[name]];
      if (key === undefined) throw new Error('seed 缺少主键: ' + name);
      stores[name].set(key, cloneValue(row));
    }
  }
  function viewOf(map) {
    return {
      get(store, key) { return Promise.resolve(map[store].has(key) ? cloneValue(map[store].get(key)) : null); },
      getAll(store) { return Promise.resolve(Array.from(map[store].values()).map(cloneValue)); },
      count(store) { return Promise.resolve(map[store].size); },
      put(store, value) {
        const key = value[KEY_PATHS[store]];
        if (key === undefined) return Promise.reject(new Error('缺少主键: ' + store));
        map[store].set(key, cloneValue(value));
        return Promise.resolve(key);
      },
      delete(store, key) { map[store].delete(key); return Promise.resolve(); },
      clear(store) { map[store].clear(); return Promise.resolve(); }
    };
  }
  const adapter = {
    name: 'memory', version: DB_VERSION,
    async get(store, key) { return stores[store].has(key) ? cloneValue(stores[store].get(key)) : null; },
    async getAll(store) { return Array.from(stores[store].values()).map(cloneValue); },
    async count(store) { return stores[store].size; },
    async put(store, value) { return viewOf(stores).put(store, value); },
    async delete(store, key) { stores[store].delete(key); },
    async clear(store) { stores[store].clear(); },
    async transaction(storeNames, mode, action) {
      const working = Object.create(null);
      for (const name of storeNames) {
        if (!stores[name]) throw new Error('未知 store: ' + name);
        working[name] = new Map(Array.from(stores[name].entries()).map(([key, value]) => [key, cloneValue(value)]));
      }
      const result = await action(viewOf(working));
      if (mode !== 'readonly') {
        for (const name of storeNames) stores[name] = working[name];
      }
      return result;
    },
    _dump() {
      const out = {};
      for (const name of ALL_STORES) out[name] = Array.from(stores[name].values()).map(cloneValue);
      return out;
    }
  };
  return adapter;
}

export async function getMeta(adapter, key, fallback = null) {
  const row = await adapter.get(STORES.META, key);
  return row && row.value !== undefined ? row.value : fallback;
}

export async function setMeta(adapter, key, value, now = Date.now()) {
  await adapter.put(STORES.META, { key, value, updatedAt: isoTime(now) });
  return value;
}

export async function deleteMeta(adapter, key) { await adapter.delete(STORES.META, key); }

export async function clearStores(adapter, names) {
  await adapter.transaction(names, 'readwrite', async (tx) => {
    for (const name of names) await tx.clear(name);
  });
}

export async function saveSessionWithOutbox(adapter, input) {
  const session = input.session;
  const outbox = input.outbox;
  if (!session || !session.id) throw new Error('session 缺少 id');
  if (!outbox || !outbox.id) throw new Error('outbox 缺少 id');
  return adapter.transaction([STORES.DRAFTS, STORES.SESSIONS, STORES.OUTBOX], 'readwrite', async (tx) => {
    await tx.put(STORES.SESSIONS, session);
    await tx.put(STORES.OUTBOX, outbox);
    if (input.draftId) await tx.delete(STORES.DRAFTS, input.draftId);
    return { session, outbox };
  });
}

export async function listOutbox(adapter, options = {}) {
  const rows = await adapter.getAll(STORES.OUTBOX);
  if (!options.workspaceId) return rows;
  return rows.filter((row) => row.workspaceId === options.workspaceId);
}

export async function listSessions(adapter, options = {}) {
  const rows = await adapter.getAll(STORES.SESSIONS);
  if (!options.workspaceId) return rows;
  return rows.filter((row) => !row.workspaceId || row.workspaceId === options.workspaceId);
}

export async function listSchedules(adapter, options = {}) {
  const rows = await adapter.getAll(STORES.SCHEDULES);
  if (!options.workspaceId) return rows;
  return rows.filter((row) => row.workspaceId === options.workspaceId);
}

export async function listConflicts(adapter, options = {}) {
  const rows = await adapter.getAll(STORES.CONFLICTS);
  const filtered = options.workspaceId ? rows.filter((row) => row.workspaceId === options.workspaceId) : rows;
  return filtered.sort((left, right) => String(right.detectedAt || '').localeCompare(String(left.detectedAt || '')));
}

export async function countOutboxSummary(adapter, options = {}) {
  const rows = await listOutbox(adapter, options);
  const summary = { pending: 0, failed: 0, conflict: 0, synced: 0, total: rows.length };
  for (const row of rows) {
    if (row.state === 'SYNCED') summary.synced += 1;
    else if (row.state === 'CONFLICT') summary.conflict += 1;
    else if (row.state === 'FAILED') summary.failed += 1;
    else summary.pending += 1;
  }
  return summary;
}

export function computeBackoff(attempts, options = {}) {
  const baseMs = options.baseMs || 5000;
  const factor = options.factor || 2;
  const capMs = options.capMs || 300000;
  const attempt = Math.max(1, Math.floor(Number(attempts) || 1));
  return Math.min(capMs, Math.round(baseMs * Math.pow(factor, attempt - 1)));
}

export function classifySyncFailure(input = {}) {
  const status = Number(input.status) || 0;
  const code = input.code || (status ? 'HTTP_' + status : 'NETWORK');
  const attempts = Math.max(1, Number(input.attempts) || 1);
  const retryAfter = Number(input.retryAfterMs) > 0 ? Math.min(Number(input.retryAfterMs), 300000) : null;
  if (status === 401) return { state: 'FAILED', retryable: false, authRequired: true, delayMs: 0, code };
  if (status === 403) {
    return { state: 'FAILED', retryable: false, authRequired: code === 'device_not_active',
      syncDisabled: code === 'sync_not_enabled', delayMs: 0, code };
  }
  if (status === 409) return { state: 'FAILED', retryable: false, receiptMismatch: true, delayMs: 0, code };
  if (status === 408 || status === 425 || status === 429 || status === 0 || status >= 500) {
    return { state: 'RETRY', retryable: true, delayMs: retryAfter || computeBackoff(attempts), code };
  }
  return { state: 'FAILED', retryable: false, delayMs: 0, code };
}

async function updateSession(tx, item, patch) {
  const key = item.entityId || item.id;
  const session = await tx.get(STORES.SESSIONS, key);
  if (session) await tx.put(STORES.SESSIONS, Object.assign({}, session, patch));
}

export async function applyPushFailure(adapter, items, failure, now = Date.now()) {
  const timestamp = isoTime(now);
  const updated = [];
  await adapter.transaction([STORES.OUTBOX, STORES.SESSIONS], 'readwrite', async (tx) => {
    for (const item of items) {
      const next = Object.assign({}, item, {
        attempts: (Number(item.attempts) || 0) + 1,
        state: failure.state,
        nextRetryAt: failure.retryable ? now + Number(failure.delayMs || 0) : 0,
        lastError: failure.code,
        authRequired: !!failure.authRequired,
        syncDisabled: !!failure.syncDisabled,
        receiptMismatch: !!failure.receiptMismatch,
        updatedAt: timestamp
      });
      await tx.put(STORES.OUTBOX, next);
      await updateSession(tx, item, {
        syncState: failure.state === 'RETRY' ? 'PENDING' : failure.state,
        lastError: failure.code,
        syncUpdatedAt: timestamp
      });
      updated.push(next);
    }
  });
  return updated;
}

export async function applyPushResponse(adapter, items, response, now = Date.now()) {
  const timestamp = isoTime(now);
  const records = response && Array.isArray(response.records) ? response.records : [];
  const byIndex = new Map();
  for (const record of records) byIndex.set(Number(record.index), record);
  const summary = { accepted: 0, duplicates: 0, conflicts: 0, missing: 0, synced: 0 };
  await adapter.transaction([STORES.OUTBOX, STORES.SESSIONS, STORES.CONFLICTS], 'readwrite', async (tx) => {
    for (let index = 0; index < items.length; index += 1) {
      const item = items[index];
      const result = byIndex.get(index);
      if (!result) {
        await tx.put(STORES.OUTBOX, Object.assign({}, item, { state: 'PENDING', lastError: 'MISSING_RESULT', updatedAt: timestamp }));
        summary.missing += 1;
        continue;
      }
      const outcome = String(result.outcome || '').toUpperCase();
      if (outcome === 'STORED' || outcome === 'DUPLICATE') {
        const next = Object.assign({}, item, {
          state: 'SYNCED', serverSeq: result.serverSeq == null ? null : Number(result.serverSeq),
          serverSha256: result.sha256 || null, lastError: null, nextRetryAt: 0, syncedAt: timestamp, updatedAt: timestamp
        });
        await tx.put(STORES.OUTBOX, next);
        await updateSession(tx, item, {
          synced: true, syncState: 'SYNCED', serverSeq: next.serverSeq, serverSha256: next.serverSha256,
          lastError: null, syncedAt: timestamp
        });
        summary.synced += 1;
        if (outcome === 'DUPLICATE') summary.duplicates += 1; else summary.accepted += 1;
        continue;
      }
      if (outcome === 'CONFLICT') {
        const next = Object.assign({}, item, {
          state: 'CONFLICT', serverSeq: result.serverSeq == null ? null : Number(result.serverSeq),
          serverSha256: result.sha256 || null, lastError: 'CONFLICT', nextRetryAt: 0, updatedAt: timestamp
        });
        await tx.put(STORES.OUTBOX, next);
        await tx.put(STORES.CONFLICTS, {
          id: 'OUTBOX:' + (item.receiptId || item.id),
          kind: 'OUTBOX', workspaceId: item.workspaceId || null, entityType: item.entityType || null,
          entityId: item.entityId || null, revision: item.revision == null ? null : Number(item.revision),
          localSha256: item.payloadSha256 || null, remoteSha256: result.sha256 || null,
          localServerSeq: null, remoteServerSeq: next.serverSeq,
          detectedAt: timestamp, reason: 'HASH_MISMATCH'
        });
        await updateSession(tx, item, { syncState: 'CONFLICT', serverSeq: next.serverSeq, lastError: 'CONFLICT', syncUpdatedAt: timestamp });
        summary.conflicts += 1;
        continue;
      }
      await tx.put(STORES.OUTBOX, Object.assign({}, item, {
        state: 'PENDING', lastError: 'UNKNOWN_OUTCOME:' + outcome, updatedAt: timestamp
      }));
      summary.missing += 1;
    }
  });
  return summary;
}

export async function applySchedule(adapter, input) {
  const record = input.record || {};
  const entityId = record.entityId;
  const revision = Number(record.revision);
  const serverSeq = record.serverSeq == null ? null : Number(record.serverSeq);
  const hash = input.payloadSha256 || record.sha256;
  if (!entityId || !Number.isInteger(revision) || !hash) throw new Error('SCHEDULE 记录缺少 entityId/revision/sha256');
  const workspaceId = input.workspaceId || null;
  const deleted = !!record.deleted;
  const timestamp = isoTime(input.now == null ? Date.now() : input.now);
  return adapter.transaction([STORES.SCHEDULES, STORES.CONFLICTS], 'readwrite', async (tx) => {
    let existing = await tx.get(STORES.SCHEDULES, entityId);
    if (existing && existing.workspaceId && workspaceId && existing.workspaceId !== workspaceId) existing = null;
    if (!existing) {
      const row = { workoutId: entityId, workspaceId, revision, deleted, schedule: input.schedule || null,
        payloadSha256: hash, serverSeq, receivedAt: timestamp, updatedAt: timestamp };
      await tx.put(STORES.SCHEDULES, row);
      return { outcome: 'applied', revision, serverSeq };
    }
    const existingRevision = Number(existing.revision);
    if (revision === existingRevision) {
      if (existing.payloadSha256 === hash) {
        if (serverSeq != null && (existing.serverSeq == null || serverSeq > existing.serverSeq)) {
          await tx.put(STORES.SCHEDULES, Object.assign({}, existing, { serverSeq, receivedAt: timestamp }));
        }
        return { outcome: 'duplicate', revision, serverSeq };
      }
      const conflict = {
        id: 'SCHEDULE:' + entityId + ':' + revision + ':' + (serverSeq == null ? 'na' : serverSeq),
        kind: 'SCHEDULE', workspaceId, entityType: 'SCHEDULE', entityId, revision,
        localSha256: existing.payloadSha256 || null, remoteSha256: hash,
        localServerSeq: existing.serverSeq == null ? null : existing.serverSeq, remoteServerSeq: serverSeq,
        localDeleted: !!existing.deleted, remoteDeleted: deleted,
        localSchedule: existing.schedule || null, remoteSchedule: input.schedule || null,
        detectedAt: timestamp, reason: 'HASH_MISMATCH'
      };
      await tx.put(STORES.CONFLICTS, conflict);
      return { outcome: 'conflict', conflict, revision, serverSeq };
    }
    if (revision > existingRevision) {
      const row = { workoutId: entityId, workspaceId, revision, deleted, schedule: input.schedule || null,
        payloadSha256: hash, serverSeq, receivedAt: timestamp, updatedAt: timestamp };
      await tx.put(STORES.SCHEDULES, row);
      return { outcome: 'applied', revision, serverSeq };
    }
    return { outcome: 'stale', revision, serverSeq };
  });
}

export async function adoptConflict(adapter, conflictId, now = Date.now()) {
  const timestamp = isoTime(now);
  return adapter.transaction([STORES.SCHEDULES, STORES.CONFLICTS], 'readwrite', async (tx) => {
    const conflict = await tx.get(STORES.CONFLICTS, conflictId);
    if (!conflict || conflict.kind !== 'SCHEDULE' || !conflict.remoteSchedule) {
      throw new Error('冲突记录不存在或不可采用');
    }
    const row = {
      workoutId: conflict.entityId, workspaceId: conflict.workspaceId, revision: conflict.revision,
      deleted: !!conflict.remoteDeleted, schedule: conflict.remoteSchedule,
      payloadSha256: conflict.remoteSha256, serverSeq: conflict.remoteServerSeq,
      receivedAt: timestamp, updatedAt: timestamp, adopted: true
    };
    await tx.put(STORES.SCHEDULES, row);
    await tx.delete(STORES.CONFLICTS, conflictId);
    return row;
  });
}

export async function dismissConflict(adapter, conflictId) {
  await adapter.delete(STORES.CONFLICTS, conflictId);
}

export async function getPendingAck(adapter, workspaceId) {
  const value = await getMeta(adapter, META.PENDING_ACK, null);
  if (!value || value.workspaceId !== workspaceId || !Number.isInteger(value.seq)) return null;
  return value;
}

export { isoTime };