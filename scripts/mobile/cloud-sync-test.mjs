/* FitnessAnalyzer 3.5-B Lite：PWA 云同步零依赖测试（node --test）。
 * 覆盖：契约 §2.1/§2.2 跨语言金标、恢复凭据、密钥信封、IndexedDB v2 结构、Outbox/退避、pull→apply→ack、
 * 冲突双方保留、离线→在线恢复、Mock BFF + 真实 HTTP E2E、静态结构契约。
 * 运行：node --test scripts/mobile/cloud-sync-test.mjs
 * 说明：Mock BFF 是测试替身，不能替代 Java Cloud Server/BFF 的集成测试；金标期望值来自 docs/3.5-B_Lite_同步契约.md。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import * as core from '../../src/resources/mobile/sync-core.mjs';
import * as model from '../../src/resources/mobile/cloud-model.mjs';
import * as store from '../../src/resources/mobile/sync-store.mjs';
import { createSyncEngine, createBffTransport, SyncHttpError } from '../../src/resources/mobile/sync-engine.mjs';
import { startMockSyncBff, localDateText } from './mock-sync-bff.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const mobileDir = path.resolve(here, '../../src/resources/mobile');
const WS = '11111111-2222-3333-4444-555555555555';
const SESSION_ENTITY = '33333333-4444-5555-6666-777777777777';
const WORKOUT_ID = '22222222-3333-4444-5555-666666666666';
const DEVICE_ID = '44444444-5555-6666-7777-888888888888';
const GOLD_SYNC_KEY_HEX = 'ee8383e70b6594abbc958d26185852a5ff477e2840df5ed4e406fd7a9750fea2';
const GOLD_KEK_HEX = '360ffa278005a827f5e35336c5e06cafa997f3bc9b00122d47b5c0dc3979d608';
const GOLD_RECORD_CIPHERTEXT = 'tFlMT11bYc772+zPHcSKvYIRkhSI/fts5nPV+wtkZeE=';
const GOLD_SESSION_PLAINTEXT_SHA = '1ff31a823fd4b0a4034cbba263ca2966e19ba0fa91f991055e6fefb53b6b0681';
const GOLD_SESSION_CIPHERTEXT = 'F5nmOE32baV9QZAr5SfhC1NsUPfO/OAIUEM+gbiuB6j/PDtwcTvnrLuYPjZ8GIb1GwxHCal6Vb6g4qf3n+WG0P+aKMsv4m7rpJ6k8FHXAw/saB78c555FTF3YVz5I75U0OgSQ9CPsNPcaJFCpgtl8CTMcfOTnYFe1AjoLNOLfZTs0DoXBTI6IqlIeNuA3zKQJVkDDzz0MqDe8exqOAa9FHg+pkhtSbvJARRv7SzpfD4EdKSASqEwZ3NvL+PfQd9sTrrEj4hvyMog8dt2dUZSIlJg/IVV6jrVCeW2RH0gE7LD/8tID3Q6kkGLi6jRTqH2fpC7X2ToHBAoMBvGpzMCL+WQPzJXAyzpvoy42cw+csOkqyB0k0J+9wcHikFoq+Ps79+qkMnkfCBrEpCT/zTrlxdBkjHJ3EIsFw7ysHnCpo1JDK1n0Tl+68n11thZ1OW6GsmWN8gdd8u+MhhK14EAIXyGFLEWUtidKzxwsjM8sksXsbU2+YcYrxy3HAmPG9HrudyfGeZKdQyCJIEW+zWub07YTHvM0Rsc2O56IGxcTbKkiNbvg+wevgQx3JxujJXiNAk+ayRQve+Rh6fam7Kn6HWShYFllE9fmRLtjgqt7trbzThdgFpgjz8LN/X5VN3C83I5vAFlkmcUAgfPpwIXL3JxG33BTGd/xFnnWiCJrNOhMg2mGZsGeqmnUpjvtfdMQVCxDsuppQAZjqx0jo93cu2UD9h6p0Xuzrk+1ZePrnSOxpfIUuuBURMeuoCR8P+XQcm48JNfYep4V9Fdh1PEYCqCGGQ21J+asZ49SxYdw0tHQ5jGJ8eZWs3I6Z/saYwydPnKN3B6RmD92rLkuWB9gSsPaSjbivzXCL8sfX2WfBSke1OJ6w4NhinA4d28c4XIpFfjomMnRIVRQPsh/TikBEVVf/4B2gw6nwyF/MVBVoEOAg0GuCaSNyl7II1cRbtNby4hRLUbaLFRbsMX/eG1DqCtaWFEI1pCRDvpx5P+VVaqcSdtV6l9xEtiAJEkjDX917fz7rdcvQ9Xl+zufKsCCXXBPXn9enaA59/9ow8n2zApD7m8NqczB/65HmuuL1aL/Fyj';
const GOLD_SESSION_NONCE_B64 = 'EBESExQVFhcYGRob';

function wmkBytes() { const bytes = new Uint8Array(32); for (let index = 0; index < 32; index += 1) bytes[index] = index; return bytes; }
function credentialBytes() { const bytes = new Uint8Array(16); for (let index = 0; index < 16; index += 1) bytes[index] = index; return bytes; }
function saltBytes() { const bytes = new Uint8Array(16); for (let index = 0; index < 16; index += 1) bytes[index] = 0x10 + index; return bytes; }
function nonceBytes(start) { const bytes = new Uint8Array(12); for (let index = 0; index < 12; index += 1) bytes[index] = (start + index) & 0xff; return bytes; }
function goldSessionNonce() { const bytes = new Uint8Array(12); for (let index = 0; index < 12; index += 1) bytes[index] = 0x10 + index; return bytes; }

async function goldSyncKey() { return core.deriveSyncKey(wmkBytes(), WS, 1); }

function goldSessionFixture() {
  return {
    format: 'FA-SYNC-SESSION/1', sessionUuid: SESSION_ENTITY, clientId: SESSION_ENTITY,
    sessionDate: '2026-12-07', planName: 'Push A', workoutUuid: WORKOUT_ID,
    sourcePlannedDate: '2026-12-07', prescriptionRevision: 3, title: 'Push A',
    startedAt: '2026-12-07T08:00:00Z', endedAt: '2026-12-07T08:40:00Z',
    zoneId: 'Asia/Shanghai', deviceId: DEVICE_ID, createdAt: '2026-12-07T08:40:05Z',
    exercises: [{ exerciseId: 1, name: 'Bench Press', sets: [{
      setUuid: '55555555-6666-7777-8888-999999999999', clientId: '55555555-6666-7777-8888-999999999999',
      revision: 1, weightKg: 60, reps: 8, completed: true, completedAt: '2026-12-07T08:10:00Z',
      rpe: 8, rir: 2, warmup: false, failed: false, restSeconds: 90
    }] }]
  };
}

function sampleSchedule(overrides = {}) {
  return Object.assign({
    format: 'FA-SYNC-SCHEDULE/1', workoutId: WORKOUT_ID, planName: 'Push A', planVersionId: 'plan-v1',
    revision: 3, scheduledDate: localDateText(), name: 'Push A', focus: 'Chest', status: 'PLANNED',
    publishedAt: '2026-12-06T12:00:00Z', deleted: false,
    exercises: [{ exerciseId: 1, name: 'Bench Press', plannedSets: 3, repsMin: 6, repsMax: 10, sets: [
      { setIndex: 0, weightKg: 60, reps: 8, warmup: false, restSeconds: 90 },
      { setIndex: 1, weightKg: 62.5, reps: 8, warmup: false, restSeconds: 90 }
    ] }]
  }, overrides);
}

function uuidFactory(prefix) {
  let index = 0;
  return () => prefix + String(++index).padStart(12, '0');
}

// ---------------------------------------------------------------------------
// §2.1 / §2.2 跨语言金标
// ---------------------------------------------------------------------------
test('金标 §2.1：HKDF-SHA256 派生 syncKey', async () => {
  const syncKey = await goldSyncKey();
  assert.equal(core.bytesToHex(syncKey), GOLD_SYNC_KEY_HEX);
  assert.equal(syncKey.length, 32);
  const again = await goldSyncKey();
  assert.equal(core.bytesToHex(again), GOLD_SYNC_KEY_HEX);
});

test('金标 §2.1：PBKDF2-HMAC-SHA256 210000 次派生 KEK', async () => {
  const kek = await core.deriveKek(credentialBytes(), saltBytes());
  assert.equal(core.bytesToHex(kek), GOLD_KEK_HEX);
});

test('金标 §2.1：AES-256-GCM 记录加密向量', async () => {
  const syncKey = await goldSyncKey();
  const result = await core.encryptRecord({
    syncKey, workspaceId: WS, entityType: 'SESSION', entityId: WORKOUT_ID, revision: 1, keyVersion: 1,
    plaintextText: '{"hello":"sync"}', nonce: nonceBytes(0)
  });
  const envelope = JSON.parse(core.utf8Decode(core.base64ToBytes(result.payload)));
  assert.equal(envelope.ciphertext, GOLD_RECORD_CIPHERTEXT);
  assert.equal(envelope.nonce, 'AAECAwQFBgcICQoL');
  assert.deepEqual(Object.keys(envelope), ['v', 'alg', 'keyVersion', 'nonce', 'ciphertext']);
  const decrypted = await core.decryptRecord(result.payload, {
    syncKey, workspaceId: WS, entityType: 'SESSION', entityId: WORKOUT_ID, revision: 1
  });
  assert.equal(decrypted.text, '{"hello":"sync"}');
});

test('金标 §2.2：完整 SESSION 明文 SHA/密文/payload 逐字节命中', async () => {
  const session = goldSessionFixture();
  const plaintext = core.serializeSession(session);
  assert.equal(plaintext.length, 803);
  assert.equal(await core.sha256Hex(plaintext), GOLD_SESSION_PLAINTEXT_SHA);
  const syncKey = await goldSyncKey();
  const encrypted = await core.encryptSessionRecord({
    syncKey, workspaceId: WS, keyVersion: 1, session, nonce: goldSessionNonce()
  });
  assert.equal(encrypted.plaintextText, plaintext);
  assert.equal(encrypted.ciphertextB64, GOLD_SESSION_CIPHERTEXT);
  assert.equal(encrypted.nonceB64, GOLD_SESSION_NONCE_B64);
  const expectedPayload = core.bytesToBase64(core.utf8Encode(core.canonicalJson({
    v: 1, alg: 'AES-256-GCM', keyVersion: 1, nonce: GOLD_SESSION_NONCE_B64, ciphertext: GOLD_SESSION_CIPHERTEXT
  })));
  assert.equal(encrypted.payload, expectedPayload);
  assert.ok(encrypted.payload.length < core.MAX_PAYLOAD_CHARS);
  assert.ok(!encrypted.payload.includes('FA-SYNC-SESSION/1'), 'payload 不得含明文标记');
  const decrypted = await core.decryptSessionRecord(encrypted.payload, {
    syncKey, workspaceId: WS, entityId: SESSION_ENTITY, revision: 1
  });
  assert.equal(decrypted.text, plaintext);
  assert.deepEqual(decrypted.json, session);
  await assert.rejects(
    core.decryptSessionRecord(encrypted.payload, { syncKey, workspaceId: WS, entityId: '55555555-6666-7777-8888-999999999999', revision: 1 }),
    (error) => error.code === 'DECRYPT_FAILED'
  );
  await assert.rejects(
    core.decryptSessionRecord(encrypted.payload, { syncKey, workspaceId: WS, entityId: SESSION_ENTITY, revision: 2 }),
    (error) => error.code === 'INVALID_SESSION'
  );
});

test('canonical 序列化：字段顺序稳定、与输入键顺序无关、非法输入拒绝', async () => {
  const session = goldSessionFixture();
  const first = core.serializeSession(session);
  const shuffled = Object.assign({}, session);
  const second = core.serializeSession(shuffled);
  assert.equal(first, second);
  assert.ok(first.indexOf('"format":"FA-SYNC-SESSION/1"') === 1);
  assert.ok(first.indexOf('"setUuid"') < first.indexOf('"weightKg"'));
  assert.throws(() => core.serializeSession(Object.assign({}, session, { sessionUuid: '' })), (error) => error.code === 'INVALID_SESSION');
  assert.throws(() => core.serializeSession(Object.assign({}, session, { exercises: [{ exerciseId: 1, name: 'X', sets: [{ setUuid: '', clientId: 'c', weightKg: 1, reps: 1 }] }] })), (error) => error.code === 'INVALID_SESSION');
});

test('SCHEDULE 记录加解密：格式/entityId 双向校验', async () => {
  const syncKey = await goldSyncKey();
  const schedule = sampleSchedule();
  const record = await core.encryptRecord({
    syncKey, workspaceId: WS, entityType: 'SCHEDULE', entityId: WORKOUT_ID, revision: 3, keyVersion: 1,
    plaintextText: core.canonicalJson(schedule)
  });
  const decoded = await core.decryptScheduleRecord(record.payload, { syncKey, workspaceId: WS, entityId: WORKOUT_ID, revision: 3 });
  assert.deepEqual(decoded.json, schedule);
  await assert.rejects(
    core.decryptScheduleRecord(record.payload, { syncKey, workspaceId: WS, entityId: '66666666-7777-8888-9999-000000000000', revision: 3 }),
    (error) => error.code === 'DECRYPT_FAILED'
  );
  const wrongFormat = await core.encryptRecord({
    syncKey, workspaceId: WS, entityType: 'SCHEDULE', entityId: WORKOUT_ID, revision: 4, keyVersion: 1,
    plaintextText: '{"format":"OTHER/1","workoutId":"' + WORKOUT_ID + '"}'
  });
  await assert.rejects(
    core.decryptScheduleRecord(wrongFormat.payload, { syncKey, workspaceId: WS, entityId: WORKOUT_ID, revision: 4 }),
    (error) => error.code === 'INVALID_SCHEDULE'
  );
});

// ---------------------------------------------------------------------------
// 恢复凭据（Crockford Base32 + 2 位校验）
// ---------------------------------------------------------------------------
test('恢复凭据：格式化/解析往返，忽略分隔符大小写与 I/L/O 混淆', async () => {
  const secret = credentialBytes();
  const display = await core.formatRecoveryCredential(secret);
  assert.equal(display, '000G-40R4-0M30-E209-185G-R38E-1WQS');
  const parsed = await core.parseRecoveryCredential(display);
  assert.equal(core.bytesToHex(parsed.secret), core.bytesToHex(secret));
  assert.equal(parsed.displayForm, display);
  const noisy = display.toLowerCase().replace(/-/g, ' ').replace(/0/g, 'O').replace(/1/g, 'I');
  const parsedNoisy = await core.parseRecoveryCredential('  ' + noisy + ' ');
  assert.equal(core.bytesToHex(parsedNoisy.secret), core.bytesToHex(secret));
});

test('恢复凭据：非 28 字符/非法字符/校验错误必须拒绝', async () => {
  const display = await core.formatRecoveryCredential(credentialBytes());
  await assert.rejects(core.parseRecoveryCredential(display.slice(0, 24)), (error) => error.code === 'INVALID_CREDENTIAL');
  await assert.rejects(core.parseRecoveryCredential(display + 'ABCD'), (error) => error.code === 'INVALID_CREDENTIAL');
  await assert.rejects(core.parseRecoveryCredential(display.replace(/^./, 'U')), (error) => error.code === 'INVALID_CREDENTIAL');
  const tampered = display.slice(0, -1) + (display.slice(-1) === 'S' ? 'T' : 'S');
  await assert.rejects(core.parseRecoveryCredential(tampered), (error) => error.code === 'INVALID_CREDENTIAL');
  await assert.rejects(core.parseRecoveryCredential('恢复凭据ABCD'), (error) => error.code === 'INVALID_CREDENTIAL');
});

// ---------------------------------------------------------------------------
// 密钥信封 KEY_ENVELOPE
// ---------------------------------------------------------------------------
test('密钥信封：PBKDF2 + AES-GCM 往返解出 32B syncKey', async () => {
  const syncKey = await goldSyncKey();
  const envelope = await core.encryptKeyEnvelope({
    syncKey, credentialSecret: credentialBytes(), workspaceId: WS, keyVersion: 1, envelopeId: 'env-gold-1',
    salt: saltBytes(), nonce: nonceBytes(0)
  });
  assert.deepEqual(Object.keys(envelope), ['v', 'alg', 'kdf', 'iterations', 'envelopeId', 'workspaceId', 'keyVersion', 'salt', 'nonce', 'ciphertext', 'aad']);
  assert.equal(envelope.iterations, 210000);
  assert.equal(envelope.kdf, 'PBKDF2-HMAC-SHA256');
  const opened = await core.decryptKeyEnvelope(envelope, credentialBytes(), { expectedWorkspaceId: WS });
  assert.equal(core.bytesToHex(opened.syncKey), GOLD_SYNC_KEY_HEX);
  assert.equal(opened.workspaceId, WS);
  assert.equal(opened.keyVersion, 1);
  assert.equal(opened.envelopeId, 'env-gold-1');
  const fromJson = await core.decryptKeyEnvelope(JSON.stringify(envelope), credentialBytes());
  assert.equal(core.bytesToHex(fromJson.syncKey), GOLD_SYNC_KEY_HEX);
});

test('密钥信封：错误凭据/工作区/AAD/迭代次数必须拒绝', async () => {
  const syncKey = await goldSyncKey();
  const envelope = await core.encryptKeyEnvelope({
    syncKey, credentialSecret: credentialBytes(), workspaceId: WS, keyVersion: 1, envelopeId: 'env-gold-2'
  });
  const wrongCredential = new Uint8Array(16).fill(7);
  await assert.rejects(core.decryptKeyEnvelope(envelope, wrongCredential), (error) => error.code === 'INVALID_CREDENTIAL');
  await assert.rejects(core.decryptKeyEnvelope(envelope, credentialBytes(), { expectedWorkspaceId: '99999999-8888-7777-6666-555555555555' }), (error) => error.code === 'WORKSPACE_MISMATCH');
  const tamperedAad = Object.assign({}, envelope, { aad: core.bytesToBase64(core.utf8Encode('FA-SYNC-ENVELOPE/1|evil')) });
  assert.throws(() => core.parseKeyEnvelope(tamperedAad), (error) => error.code === 'INVALID_ENVELOPE');
  const wrongIterations = Object.assign({}, envelope, { iterations: 200000 });
  assert.throws(() => core.parseKeyEnvelope(wrongIterations), (error) => error.code === 'UNSUPPORTED_ENVELOPE');
  const tamperedCipher = Object.assign({}, envelope, { ciphertext: envelope.ciphertext.slice(0, -4) + 'AAAA' });
  await assert.rejects(core.decryptKeyEnvelope(tamperedCipher, credentialBytes()), (error) => error.code === 'INVALID_CREDENTIAL');
});

// ---------------------------------------------------------------------------
// 纯模型：SCHEDULE -> 草稿 -> SESSION
// ---------------------------------------------------------------------------
test('日程转草稿：组级字段映射、UUID 可注入、不改写日程', async () => {
  const schedule = sampleSchedule();
  const snapshot = JSON.stringify(schedule);
  const draft = model.scheduleToDraft(schedule, { newId: uuidFactory('aaaaaaaa-0000-4000-8000-') });
  assert.equal(JSON.stringify(schedule), snapshot);
  assert.equal(draft.workoutId, WORKOUT_ID);
  assert.equal(draft.planRevision, 3);
  assert.equal(draft.date, schedule.scheduledDate);
  assert.equal(draft.exercises.length, 1);
  assert.equal(draft.exercises[0].sets.length, 2);
  assert.equal(draft.exercises[0].sets[1].weightKg, 62.5);
  assert.equal(draft.exercises[0].sets[0].done, false);
  assert.ok(draft.exercises[0].sets[0].setUuid);
});

test('draftToSession：只带已完成组，保留组级证据，序列化可解', async () => {
  const draft = model.scheduleToDraft(sampleSchedule(), { newId: uuidFactory('bbbbbbbb-0000-4000-8000-') });
  draft.exercises[0].sets[0].done = true;
  draft.exercises[0].sets[0].completedAt = '2026-12-07T08:10:00Z';
  draft.exercises[0].sets[0].rpe = 8;
  draft.exercises[0].sets[0].rir = 2;
  const session = model.draftToSession(draft, {
    sessionUuid: SESSION_ENTITY, deviceId: DEVICE_ID, endedAt: '2026-12-07T08:40:00Z', createdAt: '2026-12-07T08:40:05Z'
  });
  assert.equal(session.sessionUuid, SESSION_ENTITY);
  assert.equal(session.clientId, SESSION_ENTITY);
  assert.equal(session.workoutUuid, WORKOUT_ID);
  assert.equal(session.sourcePlannedDate, draft.scheduledDate);
  assert.equal(session.prescriptionRevision, 3);
  assert.equal(session.exercises[0].sets.length, 1);
  assert.equal(session.exercises[0].sets[0].weightKg, 60);
  assert.equal(session.exercises[0].sets[0].completedAt, '2026-12-07T08:10:00Z');
  assert.equal(session.exercises[0].sets[0].warmup, false);
  assert.equal(session.exercises[0].sets[0].restSeconds, 90);
  const text = core.serializeSession(session);
  const parsed = JSON.parse(text);
  assert.equal(parsed.format, 'FA-SYNC-SESSION/1');
  assert.equal(parsed.exercises[0].sets[0].rpe, 8);
  const empty = model.scheduleToDraft(sampleSchedule(), { newId: uuidFactory('cccccccc-0000-4000-8000-') });
  assert.throws(() => model.draftToSession(empty, { sessionUuid: SESSION_ENTITY }), (error) => error.code === 'INVALID_SESSION');
});

test('今日日程选择：按日期过滤、同 workout 取最大 revision、忽略墓碑', async () => {
  const today = localDateText();
  const rows = [
    { workoutId: WORKOUT_ID, revision: 2, deleted: false, schedule: sampleSchedule({ revision: 2, scheduledDate: today }) },
    { workoutId: WORKOUT_ID, revision: 4, deleted: false, schedule: sampleSchedule({ revision: 4, scheduledDate: today, name: 'Push A v4' }) },
    { workoutId: '77777777-8888-9999-0000-111111111111', revision: 1, deleted: true, schedule: sampleSchedule({ workoutId: '77777777-8888-9999-0000-111111111111', scheduledDate: today }) },
    { workoutId: '88888888-9999-0000-1111-222222222222', revision: 1, deleted: false, schedule: sampleSchedule({ workoutId: '88888888-9999-0000-1111-222222222222', scheduledDate: '1999-01-01' }) }
  ];
  const picked = model.collectSchedulesForDate(rows, today);
  assert.equal(picked.length, 1);
  assert.equal(picked[0].revision, 4);
  assert.equal(picked[0].schedule.name, 'Push A v4');
  assert.equal(model.collectSchedulesForDate(rows, '1999-01-01').length, 1);
});

// ---------------------------------------------------------------------------
// IndexedDB v2 结构 / 事务 / 退避分类（无浏览器，纯逻辑）
// ---------------------------------------------------------------------------
test('IndexedDB v2：库版本与 store 清单（保留 v1 drafts/sessions/outbox）', () => {
  assert.equal(store.DB_VERSION, 2);
  assert.deepEqual(Array.from(store.ALL_STORES), ['drafts', 'sessions', 'outbox', 'schedules', 'meta', 'conflicts']);
  assert.equal(store.KEY_PATHS.schedules, 'workoutId');
  assert.equal(store.KEY_PATHS.meta, 'key');
  assert.ok(store.META.SYNC_KEY);
  assert.ok(store.META.CURSOR);
  assert.ok(store.META.PENDING_ACK);
});

test('IndexedDB v2 迁移：从 v1 只新增 schedules/meta/conflicts，不重建旧 store', () => {
  const created = [];
  const existing = new Set(['drafts', 'sessions', 'outbox']);
  const db = {
    objectStoreNames: { get length() { return existing.size; }, item(index) { return Array.from(existing)[index]; } },
    createObjectStore(name) { created.push(name); existing.add(name); return {}; }
  };
  const result = store.applySchemaUpgrade(db, 1);
  assert.equal(result.oldVersion, 1);
  assert.deepEqual(created, ['schedules', 'meta', 'conflicts']);
  assert.equal(existing.size, 6);
  const freshCreated = [];
  const freshDb = {
    objectStoreNames: { get length() { return 0; }, item() { return undefined; } },
    createObjectStore(name) { freshCreated.push(name); return {}; }
  };
  store.applySchemaUpgrade(freshDb, 0);
  assert.deepEqual(freshCreated, ['drafts', 'sessions', 'outbox', 'schedules', 'meta', 'conflicts']);
});

test('meta 存储：syncKey/cursor/pendingAck 读写与删除', async () => {
  const adapter = store.createMemoryAdapter();
  await store.setMeta(adapter, store.META.SYNC_KEY, { workspaceId: WS, keyVersion: 1, base64: 'AAAA' });
  await store.setMeta(adapter, store.META.CURSOR, { workspaceId: WS, seq: 42 });
  assert.equal((await store.getMeta(adapter, store.META.SYNC_KEY)).workspaceId, WS);
  assert.equal((await store.getMeta(adapter, store.META.CURSOR)).seq, 42);
  assert.equal(await store.getMeta(adapter, store.META.PENDING_ACK, null), null);
  await store.deleteMeta(adapter, store.META.CURSOR);
  assert.equal(await store.getMeta(adapter, store.META.CURSOR, null), null);
});

test('退避：指数 5s 起、300s 封顶；失败分类矩阵', async () => {
  assert.equal(store.computeBackoff(1), 5000);
  assert.equal(store.computeBackoff(2), 10000);
  assert.equal(store.computeBackoff(3), 20000);
  assert.equal(store.computeBackoff(20), 300000);
  assert.equal(store.computeBackoff(1, { baseMs: 1000, capMs: 3000 }), 1000);
  assert.equal(store.classifySyncFailure({ status: 401 }).authRequired, true);
  assert.equal(store.classifySyncFailure({ status: 403, code: 'sync_not_enabled' }).syncDisabled, true);
  assert.equal(store.classifySyncFailure({ status: 403, code: 'device_not_active' }).authRequired, true);
  assert.equal(store.classifySyncFailure({ status: 409 }).receiptMismatch, true);
  const retry = store.classifySyncFailure({ status: 500, attempts: 2 });
  assert.equal(retry.state, 'RETRY');
  assert.equal(retry.delayMs, 10000);
  assert.equal(store.classifySyncFailure({ status: 0, attempts: 1 }).delayMs, 5000);
  assert.equal(store.classifySyncFailure({ status: 429, retryAfterMs: 2500, attempts: 1 }).delayMs, 2500);
  assert.equal(store.classifySyncFailure({ status: 400 }).retryable, false);
});

// ---------------------------------------------------------------------------
// BFF transport（真实 HTTP 到 Mock BFF）
// ---------------------------------------------------------------------------
test('BFF transport：session/workspaces/changes/state/ack 真实 HTTP 往返', async () => {
  const bff = await startMockSyncBff();
  try {
    await bff.seedKeyEnvelope();
    await bff.seedSchedule({ scheduledDate: localDateText() });
    const transport = createBffTransport({ origin: bff.url, timeoutMs: 5000 });
    const session = await transport.session();
    assert.equal(session.authenticated, true);
    assert.equal(session.account.email, 'demo@example.test');
    const workspaces = await transport.workspaces();
    assert.equal(workspaces.workspaces.length, 1);
    assert.equal(workspaces.workspaces[0].id, WS);
    const page = await transport.changes(WS, 0, 10);
    assert.equal(page.records.length, 2);
    assert.deepEqual(page.records.map((row) => row.entityType), ['KEY_ENVELOPE', 'SCHEDULE']);
    assert.equal(page.nextSeq, 2);
    assert.equal(page.hasMore, false);
    assert.equal(page.serverMaxSeq, 2);
    const stateBefore = await transport.state(WS);
    assert.equal(stateBefore.lastAckSeq, 0);
    const acked = await transport.ack(WS, page.nextSeq);
    assert.equal(acked.acknowledgedCursor, 2);
    const stateAfter = await transport.state(WS);
    assert.equal(stateAfter.lastAckSeq, 2);
    const push = await transport.push(WS, {
      receiptId: 'aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee', deviceId: DEVICE_ID,
      records: [{ entityType: 'SESSION', entityId: SESSION_ENTITY, revision: 1, deleted: false,
        clientCreatedAt: new Date().toISOString(), payload: 'opaque-payload-1' }]
    });
    assert.equal(push.accepted, 1);
    assert.equal(push.records[0].outcome, 'STORED');
    assert.equal(push.serverMaxSeq, 3);
    assert.equal(bff.state.records.length, 3);
  } finally { await bff.close(); }
});

test('BFF transport：401/403/409/400/网络/超时错误映射', async () => {
  const bff = await startMockSyncBff();
  try {
    const transport = createBffTransport({ origin: bff.url, timeoutMs: 5000 });
    bff.state.syncEnabled = false;
    await assert.rejects(transport.changes(WS, 0, 10), (error) => error instanceof SyncHttpError && error.status === 403 && error.code === 'sync_not_enabled');
    bff.state.syncEnabled = true;
    bff.resetSession(false);
    const loggedOut = await transport.session();
    assert.equal(loggedOut.authenticated, false);
    await assert.rejects(transport.workspaces(), (error) => error.status === 401 && error.code === 'not_authenticated');
    bff.resetSession(true);
    await assert.rejects(transport.push(WS, { receiptId: 'bbbbbbbb-cccc-4ddd-8eee-ffffffffffff', deviceId: DEVICE_ID, records: [] }),
      (error) => error.status === 400 && error.code === 'too_many_records');
    const first = await transport.push(WS, { receiptId: 'cccccccc-dddd-4eee-8fff-000000000000', deviceId: DEVICE_ID,
      records: [{ entityType: 'SESSION', entityId: SESSION_ENTITY, revision: 1, payload: 'receipt-payload-a' }] });
    assert.equal(first.accepted, 1);
    await assert.rejects(transport.push(WS, { receiptId: 'cccccccc-dddd-4eee-8fff-000000000000', deviceId: DEVICE_ID,
      records: [{ entityType: 'SESSION', entityId: SESSION_ENTITY, revision: 1, payload: 'receipt-payload-b' }] }),
      (error) => error.status === 409 && error.code === 'receipt_mismatch');
    const unreachable = createBffTransport({ origin: 'http://127.0.0.1:1', timeoutMs: 2000 });
    await assert.rejects(unreachable.session(), (error) => error instanceof SyncHttpError && error.status === 0 && error.code === 'NETWORK');
    const hangingFetch = (url, init) => new Promise((resolve, reject) => {
      init.signal.addEventListener('abort', () => reject(Object.assign(new Error('aborted'), { name: 'AbortError' })));
    });
    const slow = createBffTransport({ fetchImpl: hangingFetch, timeoutMs: 50 });
    await assert.rejects(slow.session(), (error) => error.status === 0 && error.code === 'TIMEOUT');
  } finally { await bff.close(); }
});

// ---------------------------------------------------------------------------
// 引擎：解锁 / pull→apply→ack / push 幂等 / 离线→在线 / 冲突 / 轮换
// ---------------------------------------------------------------------------
function wrapTransport(inner) {
  const flags = { offline: false, ackStatus: 0, pushStatus: 0, ackHooks: [] };
  return {
    flags,
    session: () => inner.session(),
    workspaces: () => inner.workspaces(),
    changes: (...args) => {
      if (flags.offline) return Promise.reject(new SyncHttpError(0, 'NETWORK', 'offline'));
      return inner.changes(...args);
    },
    push: (...args) => {
      if (flags.offline) return Promise.reject(new SyncHttpError(0, 'NETWORK', 'offline'));
      if (flags.pushStatus) return Promise.reject(new SyncHttpError(flags.pushStatus, 'PUSH_FAULT', 'push fault'));
      return inner.push(...args);
    },
    state: () => inner.state(),
    logout: () => inner.logout(),
    ack: async (...args) => {
      for (const hook of flags.ackHooks) await hook(args[1], args[0]);
      if (flags.offline) throw new SyncHttpError(0, 'NETWORK', 'offline');
      if (flags.ackStatus) throw new SyncHttpError(flags.ackStatus, 'ACK_FAULT', 'ack fault');
      return inner.ack(...args);
    }
  };
}

async function makeOutboxRow(session, syncKey, workspaceId, receiptId) {
  const encrypted = await core.encryptSessionRecord({ syncKey, workspaceId, keyVersion: 1, session });
  const timestamp = new Date().toISOString();
  return {
    id: receiptId, receiptId, workspaceId, entityType: 'SESSION', entityId: session.sessionUuid,
    revision: 1, deleted: false, payload: encrypted.payload, payloadSha256: encrypted.sha256,
    plaintextText: encrypted.plaintextText, serverSeq: null, attempts: 0, nextRetryAt: 0,
    lastError: null, state: 'PENDING', createdAt: timestamp, clientCreatedAt: timestamp
  };
}

function draftWithFirstSetDone() {
  const draft = model.scheduleToDraft(sampleSchedule(), { newId: uuidFactory('dddddddd-0000-4000-8000-') });
  draft.exercises[0].sets[0].done = true;
  draft.exercises[0].sets[0].completedAt = '2026-12-07T08:10:00Z';
  draft.exercises[0].sets[0].rpe = 8;
  draft.exercises[0].sets[0].rir = 2;
  return draft;
}

test('引擎：错误凭据/缺少信封必须拒绝，正确凭据解锁并持久化 syncKey', async () => {
  const bffNoEnvelope = await startMockSyncBff();
  try {
    const adapter = store.createMemoryAdapter();
    const engine = createSyncEngine({ adapter, transport: createBffTransport({ origin: bffNoEnvelope.url }) });
    engine.setWorkspace(WS);
    await assert.rejects(engine.unlock({ workspaceId: WS, credential: bffNoEnvelope.credentialDisplay }), (error) => error.code === 'NO_ENVELOPE');
    assert.equal(engine.ready, false);
  } finally { await bffNoEnvelope.close(); }
  const bff = await startMockSyncBff();
  try {
    await bff.seedKeyEnvelope();
    const adapter = store.createMemoryAdapter();
    const engine = createSyncEngine({ adapter, transport: createBffTransport({ origin: bff.url }) });
    engine.setWorkspace(WS);
    const wrongSecret = new Uint8Array(16).fill(7);
    const wrongDisplay = await core.formatRecoveryCredential(wrongSecret);
    await assert.rejects(engine.unlock({ workspaceId: WS, credential: wrongDisplay }), (error) => error.code === 'INVALID_CREDENTIAL');
    assert.equal(engine.ready, false);
    assert.equal(await store.getMeta(adapter, store.META.SYNC_KEY, null), null);
    const unlocked = await engine.unlock({ workspaceId: WS, credential: bff.credentialDisplay });
    assert.equal(unlocked.workspaceId, WS);
    assert.equal(unlocked.keyVersion, 1);
    assert.equal(engine.ready, true);
    const keyMeta = await store.getMeta(adapter, store.META.SYNC_KEY, null);
    assert.equal(keyMeta.workspaceId, WS);
    assert.equal(keyMeta.keyVersion, 1);
    assert.equal(core.bytesToHex(new Uint8Array(keyMeta.bytes)), core.bytesToHex(bff.syncKey));
    const engine2 = createSyncEngine({ adapter, transport: createBffTransport({ origin: bff.url }) });
    engine2.setWorkspace(WS);
    assert.equal(engine2.restoreKeyFromMeta(keyMeta), true);
    assert.equal(engine2.ready, true);
    const status = await engine.status();
    assert.equal(status.ready, true);
    assert.equal(status.keyStored, true);
    assert.equal(status.outbox.total, 0);
  } finally { await bff.close(); }
});

test('引擎：pull→apply→ack 顺序与 ack 失败重试（分页 2 条/页）', async () => {
  const bff = await startMockSyncBff();
  try {
    await bff.seedKeyEnvelope();
    await bff.seedSchedule({ scheduledDate: localDateText(), workoutId: '10000000-0000-4000-8000-000000000001', name: 'S1' });
    await bff.seedSchedule({ scheduledDate: localDateText(), workoutId: '10000000-0000-4000-8000-000000000002', name: 'S2' });
    const adapter = store.createMemoryAdapter();
    const transport = wrapTransport(createBffTransport({ origin: bff.url }));
    const engine = createSyncEngine({ adapter, transport, pullLimit: 2 });
    engine.setWorkspace(WS);
    await engine.unlock({ workspaceId: WS, credential: bff.credentialDisplay });
    const ackSnapshots = [];
    transport.flags.ackHooks.push(async (cursor) => {
      const rows = await store.listSchedules(adapter, { workspaceId: WS });
      ackSnapshots.push({ cursor, scheduleCount: rows.length });
    });
    const summary = await engine.pullChanges();
    assert.equal(summary.pages, 2);
    assert.equal(summary.records, 3);
    assert.deepEqual(ackSnapshots, [{ cursor: 2, scheduleCount: 1 }, { cursor: 3, scheduleCount: 2 }]);
    assert.equal(summary.acked, true);
    assert.equal(bff.state.device.lastAckSeq, 3);
    assert.equal((await store.getMeta(adapter, store.META.CURSOR, null)).seq, 3);
    const schedules = await store.listSchedules(adapter, { workspaceId: WS });
    assert.equal(schedules.length, 2);
    const empty = await engine.pullChanges();
    assert.equal(empty.records, 0);
    assert.equal(empty.acked, false);
    assert.equal(bff.state.ackRequests.length, 2);
    await bff.seedSchedule({ scheduledDate: localDateText(), workoutId: '10000000-0000-4000-8000-000000000003', name: 'S3' });
    transport.flags.ackStatus = 500;
    const ackFailed = await engine.pullChanges();
    assert.equal(ackFailed.records, 1);
    assert.equal(ackFailed.acked, false);
    assert.equal(ackFailed.ackError.status, 500);
    assert.equal((await store.getMeta(adapter, store.META.CURSOR, null)).seq, 4);
    assert.equal((await store.getPendingAck(adapter, WS)).seq, 4);
    transport.flags.ackStatus = 0;
    const ackRetried = await engine.ackPending();
    assert.equal(ackRetried.acked, true);
    assert.equal(ackRetried.cursor, 4);
    assert.equal(await store.getPendingAck(adapter, WS), null);
    assert.equal(bff.state.device.lastAckSeq, 4);
  } finally { await bff.close(); }
});

test('引擎：离线新增→在线 push/pull/ack→幂等重放→日程冲突→密钥轮换', async () => {
  const bff = await startMockSyncBff();
  try {
    await bff.seedKeyEnvelope();
    await bff.seedSchedule({ scheduledDate: localDateText() });
    const adapter = store.createMemoryAdapter();
    const transport = wrapTransport(createBffTransport({ origin: bff.url }));
    const engine = createSyncEngine({ adapter, transport });
    engine.setWorkspace(WS);
    await engine.unlock({ workspaceId: WS, credential: bff.credentialDisplay });
    const firstPull = await engine.pullChanges();
    assert.equal(firstPull.schedules, 1);
    assert.equal(firstPull.cursor, 2);
    const rows = await store.listSchedules(adapter, { workspaceId: WS });
    assert.equal(rows.length, 1);
    assert.equal(rows[0].schedule.name, 'Push A');
    // 离线新增：草稿 -> SESSION 明文 -> 加密 -> 同一事务写 sessions + outbox
    const draft = draftWithFirstSetDone();
    await adapter.put('drafts', draft);
    const sessionPlain = model.draftToSession(draft, {
      sessionUuid: SESSION_ENTITY, deviceId: DEVICE_ID,
      endedAt: '2026-12-07T08:40:00Z', createdAt: '2026-12-07T08:40:05Z'
    });
    const receiptId = 'eeeeeeee-ffff-4000-8000-111111111111';
    const outbox = await makeOutboxRow(Object.assign({}, sessionPlain, { id: sessionPlain.sessionUuid }), bff.syncKey, WS, receiptId);
    await engine.enqueueSession({
      session: Object.assign({}, sessionPlain, { id: sessionPlain.sessionUuid, syncState: 'PENDING' }),
      outbox, draftId: draft.id
    });
    assert.equal(await adapter.get('drafts', draft.id), null);
    assert.equal((await adapter.getAll('sessions')).length, 1);
    assert.equal((await adapter.getAll('outbox')).length, 1);
    const storedOutbox = await adapter.get('outbox', receiptId);
    assert.equal(storedOutbox.state, 'PENDING');
    assert.ok(storedOutbox.payload && !storedOutbox.payload.includes('FA-SYNC-SESSION/1'));
    // 离线 → push 失败进入 RETRY，不丢数据、不产生服务端记录
    transport.flags.offline = true;
    const offline = await engine.syncNow();
    assert.equal(offline.offline, true);
    const retryRow = await adapter.get('outbox', receiptId);
    assert.equal(retryRow.state, 'RETRY');
    assert.equal(retryRow.attempts, 1);
    assert.ok(retryRow.nextRetryAt > Date.now() - 1000);
    assert.equal(retryRow.lastError, 'NETWORK');
    assert.equal(bff.state.records.length, 2);
    assert.equal((await adapter.get('sessions', SESSION_ENTITY)).syncState, 'PENDING');
    // 网络恢复：push STORED + pull 自身记录（忽略）并 ack
    transport.flags.offline = false;
    const online = await engine.syncNow({ manual: true });
    assert.equal(online.push.items, 1);
    assert.equal(online.push.summary.accepted, 1);
    assert.equal(online.push.summary.synced, 1);
    assert.equal(bff.state.records.length, 3);
    const syncedRow = await adapter.get('outbox', receiptId);
    assert.equal(syncedRow.state, 'SYNCED');
    assert.equal(syncedRow.serverSeq, 3);
    assert.equal((await adapter.get('sessions', SESSION_ENTITY)).synced, true);
    assert.equal((await store.getMeta(adapter, store.META.CURSOR, null)).seq, 3);
    assert.equal(bff.state.device.lastAckSeq, 3);
    const pushed = bff.state.records.find((row) => row.entityType === 'SESSION');
    assert.equal(pushed.entityId, SESSION_ENTITY);
    assert.ok(!pushed.payload.includes('FA-SYNC-SESSION/1'));
    const decrypted = await core.decryptSessionRecord(pushed.payload, { syncKey: bff.syncKey, workspaceId: WS, entityId: SESSION_ENTITY, revision: 1 });
    assert.equal(decrypted.json.planName, 'Push A');
    assert.equal(decrypted.json.exercises[0].sets.length, 1);
    assert.equal(decrypted.json.exercises[0].sets[0].weightKg, 60);
    assert.equal(decrypted.json.exercises[0].sets[0].completedAt, '2026-12-07T08:10:00Z');
    // 幂等 a：同一 receiptId 重放（模拟标记 SYNCED 前崩溃）
    await adapter.put('outbox', Object.assign({}, syncedRow, { state: 'PENDING', serverSeq: null }));
    const replay = await engine.syncNow({ manual: true });
    assert.equal(replay.push.summary.accepted, 1);
    assert.equal(bff.state.records.length, 3);
    assert.equal((await adapter.get('outbox', receiptId)).state, 'SYNCED');
    // 幂等 b：换 receiptId 同 payload，服务端按内容去重 DUPLICATE
    const rowForDup = Object.assign({}, await adapter.get('outbox', receiptId), {
      id: 'ffffffff-0000-4000-8000-222222222222', receiptId: 'ffffffff-0000-4000-8000-222222222222',
      state: 'PENDING', serverSeq: null
    });
    await adapter.delete('outbox', receiptId);
    await adapter.put('outbox', rowForDup);
    const duplicate = await engine.syncNow({ manual: true });
    assert.equal(duplicate.push.summary.duplicates, 1);
    assert.equal(bff.state.records.length, 3);
    assert.equal((await adapter.get('outbox', rowForDup.id)).state, 'SYNCED');
    // 冲突：同 workoutId+revision 不同内容 → 本地缓存不静默覆盖，冲突可见，可显式采用远端
    await bff.seedSchedule({ scheduledDate: localDateText(), revision: 3, name: 'Push A (edited)' });
    const conflictPull = await engine.pullChanges();
    assert.equal(conflictPull.conflicts, 1);
    assert.equal(conflictPull.conflictRows[0].kind, 'SCHEDULE');
    const cached = await adapter.get('schedules', WORKOUT_ID);
    assert.equal(cached.schedule.name, 'Push A');
    const conflicts = await store.listConflicts(adapter, { workspaceId: WS });
    assert.equal(conflicts.length, 1);
    assert.notEqual(conflicts[0].localSha256, conflicts[0].remoteSha256);
    const adopted = await store.adoptConflict(adapter, conflicts[0].id);
    assert.equal(adopted.schedule.name, 'Push A (edited)');
    assert.equal((await store.listConflicts(adapter, { workspaceId: WS })).length, 0);
    // 密钥轮换：更高 keyVersion 信封 → NEEDS_UNLOCK，游标不前进
    const syncKeyV2 = await core.deriveSyncKey(wmwForTest(), WS, 2);
    const envelopeV2 = await core.encryptKeyEnvelope({
      syncKey: syncKeyV2, credentialSecret: bff.credentialSecret, workspaceId: WS, keyVersion: 2, envelopeId: 'env-v2'
    });
    await bff.addRecord({ entityType: 'KEY_ENVELOPE', entityId: 'sync-key-v2', revision: 1, payload: JSON.stringify(envelopeV2) });
    const cursorBeforeRotation = (await store.getMeta(adapter, store.META.CURSOR, null)).seq;
    await assert.rejects(engine.pullChanges(), (error) => error.code === 'NEEDS_UNLOCK');
    assert.equal((await store.getMeta(adapter, store.META.CURSOR, null)).seq, cursorBeforeRotation);
    const status = await engine.status();
    assert.equal(status.outbox.synced >= 1, true);
  } finally { await bff.close(); }
});

function wmwForTest() { const bytes = new Uint8Array(32); for (let index = 0; index < 32; index += 1) bytes[index] = index; return bytes; }

test('引擎：enqueueSessionFromPlaintext 同事务写 sessions+outbox，payload 为密文', async () => {
  const bff = await startMockSyncBff();
  try {
    await bff.seedKeyEnvelope();
    const adapter = store.createMemoryAdapter();
    const engine = createSyncEngine({ adapter, transport: createBffTransport({ origin: bff.url }) });
    engine.setWorkspace(WS);
    await engine.unlock({ workspaceId: WS, credential: bff.credentialDisplay });
    const draft = draftWithFirstSetDone();
    await adapter.put('drafts', draft);
    const session = model.draftToSession(draft, {
      sessionUuid: SESSION_ENTITY, deviceId: DEVICE_ID, endedAt: '2026-12-07T08:40:00Z', createdAt: '2026-12-07T08:40:05Z'
    });
    const result = await engine.enqueueSessionFromPlaintext({ session, draftId: draft.id });
    assert.ok(core.isUuid(result.receiptId));
    assert.equal(result.outbox.entityId, SESSION_ENTITY);
    assert.equal(result.outbox.state, 'PENDING');
    assert.equal(result.outbox.serverSeq, null);
    assert.ok(!result.outbox.payload.includes('FA-SYNC-SESSION/1'));
    assert.equal(await adapter.get('drafts', draft.id), null);
    const storedSession = await adapter.get('sessions', SESSION_ENTITY);
    assert.equal(storedSession.id, SESSION_ENTITY);
    assert.equal(storedSession.workspaceId, WS);
    assert.equal(storedSession.syncState, 'PENDING');
    const decrypted = await core.decryptSessionRecord(result.outbox.payload, {
      syncKey: bff.syncKey, workspaceId: WS, entityId: SESSION_ENTITY, revision: 1
    });
    assert.equal(decrypted.json.sessionUuid, SESSION_ENTITY);
    assert.equal(decrypted.json.exercises[0].sets.length, 1);
  } finally { await bff.close(); }
});

// ---------------------------------------------------------------------------
// 静态结构契约（不替代运行时验证，只防止入口/缓存回归）
// ---------------------------------------------------------------------------
test('静态结构：云模式入口、SW v3 不缓存 API、manifest 相对作用域', () => {
  const index = readFileSync(path.join(mobileDir, 'index.html'), 'utf8');
  assert.ok(index.includes('id="cloud-login-screen"'));
  assert.ok(index.includes('id="cloud-workspace-screen"'));
  assert.ok(index.includes('id="cloud-unlock-screen"'));
  assert.ok(index.includes('id="cloud-panel"'));
  assert.ok(index.includes('id="cloud-credential"'));
  assert.ok(index.includes('<script src="app.js"></script>'));
  assert.ok(!index.includes('type="module"'), 'index.html 不得直接加载 module（局域网 ApiServer 无 .mjs MIME）');
  const app = readFileSync(path.join(mobileDir, 'app.js'), 'utf8');
  assert.ok(app.includes("path.indexOf('/app/') === 0"));
  assert.ok(app.includes("import('./cloud-app.mjs')"));
  const cloudApp = readFileSync(path.join(mobileDir, 'cloud-app.mjs'), 'utf8');
  for (const specifier of ['./sync-core.mjs', './sync-engine.mjs', './sync-store.mjs', './cloud-model.mjs']) {
    assert.ok(cloudApp.includes(specifier), 'cloud-app 应导入 ' + specifier);
  }
  assert.ok(cloudApp.includes('createSyncEngine'));
  const sw = readFileSync(path.join(mobileDir, 'sw.js'), 'utf8');
  assert.ok(sw.includes('fa-mobile-shell-v3'));
  assert.ok(sw.includes("url.pathname.startsWith('/api/')"));
  assert.ok(sw.includes('cloud-app.mjs'));
  assert.ok(sw.includes('sync-core.mjs'));
  const manifest = JSON.parse(readFileSync(path.join(mobileDir, 'manifest.webmanifest'), 'utf8'));
  assert.equal(manifest.start_url, './');
  assert.equal(manifest.scope, './');
  const engine = readFileSync(path.join(mobileDir, 'sync-engine.mjs'), 'utf8');
  assert.ok(engine.includes('/api/session'));
  assert.ok(engine.includes('/changes?afterSeq='));
  assert.ok(engine.includes('/push'));
  assert.ok(engine.includes('/ack'));
});


