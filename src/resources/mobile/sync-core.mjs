/* FitnessAnalyzer 3.5-B Lite PWA sync core. Pure ES module: browser (window.FASyncCore) + Node import. */

export const SESSION_FORMAT = 'FA-SYNC-SESSION/1';
export const SCHEDULE_FORMAT = 'FA-SYNC-SCHEDULE/1';
export const SYNC_KEY_FORMAT = 'FA-SYNC-KEY/1';
export const RECORD_ENVELOPE_VERSION = 1;
export const RECORD_ALG = 'AES-256-GCM';
export const ENVELOPE_KDF = 'PBKDF2-HMAC-SHA256';
export const PBKDF2_ITERATIONS = 210000;
export const SYNC_KEY_KDF_SALT = 'FA-SYNC-KDF/1';
export const RECORD_AAD_PREFIX = 'FA-SYNC-RECORD/1';
export const ENVELOPE_AAD_PREFIX = 'FA-SYNC-ENVELOPE/1';
export const MAX_PAYLOAD_CHARS = 262144;
export const ENTITY_TYPES = ['SCHEDULE', 'SESSION', 'KEY_ENVELOPE', 'SYNC_CONFLICT'];

const BASE64_ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
const CROCKFORD_ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
const CROCKFORD_VALUES = (() => {
  const map = Object.create(null);
  for (let index = 0; index < CROCKFORD_ALPHABET.length; index += 1) {
    map[CROCKFORD_ALPHABET[index]] = index;
  }
  return map;
})();

export class SyncCoreError extends Error {
  constructor(code, message, cause) {
    super(message || code);
    this.name = 'SyncCoreError';
    this.code = code;
    if (cause !== undefined) this.cause = cause;
  }
}

function getCrypto() {
  const api = globalThis.crypto;
  if (!api || !api.subtle) {
    throw new SyncCoreError('CRYPTO_UNAVAILABLE', 'Web Crypto API 不可用，请使用 HTTPS 或 localhost 打开');
  }
  return api;
}

export function asBytes(value) {
  if (value instanceof Uint8Array) return value;
  if (value instanceof ArrayBuffer) return new Uint8Array(value);
  if (Array.isArray(value)) return new Uint8Array(value);
  if (value && value.buffer instanceof ArrayBuffer) {
    return new Uint8Array(value.buffer, value.byteOffset || 0, value.byteLength || value.buffer.byteLength);
  }
  throw new SyncCoreError('INVALID_BYTES', '需要字节数组');
}

export function randomBytes(length) {
  const bytes = new Uint8Array(length);
  getCrypto().getRandomValues(bytes);
  return bytes;
}

export function randomUuid() {
  const bytes = randomBytes(16);
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  return bytesToHex(bytes, true);
}

export function bytesToHex(bytes, withDashes) {
  const input = asBytes(bytes);
  let out = '';
  for (let index = 0; index < input.length; index += 1) {
    out += input[index].toString(16).padStart(2, '0');
  }
  if (!withDashes) return out;
  return out.slice(0, 8) + '-' + out.slice(8, 12) + '-' + out.slice(12, 16) + '-' + out.slice(16, 20) + '-' + out.slice(20);
}

export function hexToBytes(text) {
  if (typeof text !== 'string' || text.length % 2 !== 0) {
    throw new SyncCoreError('INVALID_HEX', '十六进制文本长度不合法');
  }
  const bytes = new Uint8Array(text.length / 2);
  for (let index = 0; index < bytes.length; index += 1) {
    const byte = Number.parseInt(text.slice(index * 2, index * 2 + 2), 16);
    if (!Number.isInteger(byte)) throw new SyncCoreError('INVALID_HEX', '十六进制文本不合法');
    bytes[index] = byte;
  }
  return bytes;
}

export function bytesToBase64(value) {
  const bytes = asBytes(value);
  let out = '';
  for (let index = 0; index < bytes.length; index += 3) {
    const b0 = bytes[index];
    const has1 = index + 1 < bytes.length;
    const has2 = index + 2 < bytes.length;
    const b1 = has1 ? bytes[index + 1] : 0;
    const b2 = has2 ? bytes[index + 2] : 0;
    const triple = (b0 << 16) | (b1 << 8) | b2;
    out += BASE64_ALPHABET[(triple >>> 18) & 63];
    out += BASE64_ALPHABET[(triple >>> 12) & 63];
    out += has1 ? BASE64_ALPHABET[(triple >>> 6) & 63] : '=';
    out += has2 ? BASE64_ALPHABET[triple & 63] : '=';
  }
  return out;
}

export function base64ToBytes(text) {
  if (typeof text !== 'string') throw new SyncCoreError('INVALID_BASE64', 'Base64 必须是字符串');
  if (text.length === 0) return new Uint8Array(0);
  if (text.length % 4 !== 0) throw new SyncCoreError('INVALID_BASE64', 'Base64 长度不合法');
  let padding = 0;
  if (text.endsWith('==')) padding = 2;
  else if (text.endsWith('=')) padding = 1;
  const dataLength = text.length - padding;
  for (let index = 0; index < dataLength; index += 1) {
    if (BASE64_ALPHABET.indexOf(text[index]) < 0) throw new SyncCoreError('INVALID_BASE64', 'Base64 字符不合法');
  }
  for (let index = dataLength; index < text.length; index += 1) {
    if (text[index] !== '=') throw new SyncCoreError('INVALID_BASE64', 'Base64 填充不合法');
  }
  const bytes = new Uint8Array((text.length / 4) * 3 - padding);
  let position = 0;
  for (let index = 0; index < text.length; index += 4) {
    const c0 = BASE64_ALPHABET.indexOf(text[index]);
    const c1 = BASE64_ALPHABET.indexOf(text[index + 1]);
    const c2 = text[index + 2] === '=' ? 0 : BASE64_ALPHABET.indexOf(text[index + 2]);
    const c3 = text[index + 3] === '=' ? 0 : BASE64_ALPHABET.indexOf(text[index + 3]);
    const triple = (c0 << 18) | (c1 << 12) | (c2 << 6) | c3;
    if (position < bytes.length) bytes[position++] = (triple >>> 16) & 255;
    if (position < bytes.length) bytes[position++] = (triple >>> 8) & 255;
    if (position < bytes.length) bytes[position++] = triple & 255;
  }
  return bytes;
}

export function utf8Encode(text) {
  return new TextEncoder().encode(String(text));
}

export function utf8Decode(bytes) {
  return new TextDecoder('utf-8', { fatal: true }).decode(asBytes(bytes));
}

export async function sha256Bytes(value) {
  const input = typeof value === 'string' ? utf8Encode(value) : asBytes(value);
  const digest = await getCrypto().subtle.digest('SHA-256', input);
  return new Uint8Array(digest);
}

export async function sha256Hex(value) {
  return bytesToHex(await sha256Bytes(value));
}

export async function deterministicUuid(seed) {
  const bytes = (await sha256Bytes(String(seed))).slice(0, 16);
  bytes[6] = (bytes[6] & 0x0f) | 0x50;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  return bytesToHex(bytes, true);
}

export function isUuid(value) {
  if (typeof value !== 'string' || value.length !== 36) return false;
  for (let index = 0; index < 36; index += 1) {
    const char = value[index];
    if (index === 8 || index === 13 || index === 18 || index === 23) {
      if (char !== '-') return false;
    } else if (BASE64_ALPHABET.indexOf(char) >= 0 && char >= 'A' && char <= 'F') {
      continue;
    } else if (char >= '0' && char <= '9') {
      continue;
    } else if (char >= 'a' && char <= 'f') {
      continue;
    } else {
      return false;
    }
  }
  return true;
}

function crockfordValue(char) {
  if (char === 'I' || char === 'L') return 1;
  if (char === 'O') return 0;
  const value = CROCKFORD_VALUES[char];
  return value === undefined ? -1 : value;
}

function credentialChecksum(secret) {
  return sha256Bytes(secret).then((digest) => ((digest[0] & 0xff) << 2) | ((digest[1] & 0xff) >>> 6));
}

async function encodeCredential(secret) {
  const bytes = asBytes(secret);
  if (bytes.length !== 16) throw new SyncCoreError('INVALID_CREDENTIAL', '恢复凭据熵必须为 16 字节');
  const chars = [];
  let buffer = 0;
  let bits = 0;
  for (let index = 0; index < bytes.length; index += 1) {
    buffer = (buffer << 8) | bytes[index];
    bits += 8;
    while (bits >= 5) {
      bits -= 5;
      chars.push(CROCKFORD_ALPHABET[(buffer >>> bits) & 31]);
      buffer &= (1 << bits) - 1;
    }
  }
  if (bits > 0) chars.push(CROCKFORD_ALPHABET[(buffer << (5 - bits)) & 31]);
  if (chars.length !== 26) throw new SyncCoreError('INTERNAL_ERROR', '恢复凭据编码长度异常');
  const checksum = await credentialChecksum(bytes);
  chars.push(CROCKFORD_ALPHABET[(checksum >>> 5) & 31]);
  chars.push(CROCKFORD_ALPHABET[checksum & 31]);
  return chars.join('');
}

export async function formatRecoveryCredential(secret) {
  const compact = await encodeCredential(secret);
  return compact.match(/.{1,4}/g).join('-');
}

export async function parseRecoveryCredential(display) {
  if (typeof display !== 'string') throw new SyncCoreError('INVALID_CREDENTIAL', '请输入恢复凭据');
  let normalized = '';
  for (let index = 0; index < display.length; index += 1) {
    const char = display[index];
    if (char === '-' || char === ' ') continue;
    if (char.charCodeAt(0) > 0x7f) throw new SyncCoreError('INVALID_CREDENTIAL', '恢复凭据包含非法字符');
    const upper = char.toUpperCase();
    if (upper === 'U') throw new SyncCoreError('INVALID_CREDENTIAL', '恢复凭据包含非法字符');
    normalized += upper;
  }
  if (normalized.length !== 28) throw new SyncCoreError('INVALID_CREDENTIAL', '恢复凭据应为 28 个字符');
  const values = [];
  for (let index = 0; index < normalized.length; index += 1) {
    const value = crockfordValue(normalized[index]);
    if (value < 0) throw new SyncCoreError('INVALID_CREDENTIAL', '恢复凭据包含非法字符');
    values.push(value);
  }
  if ((values[25] & 3) !== 0) throw new SyncCoreError('INVALID_CREDENTIAL', '恢复凭据尾部填充位不合法');
  const secret = new Uint8Array(16);
  let buffer = 0;
  let bits = 0;
  let position = 0;
  for (let index = 0; index < 26; index += 1) {
    buffer = (buffer << 5) | values[index];
    bits += 5;
    while (bits >= 8) {
      bits -= 8;
      secret[position++] = (buffer >>> bits) & 255;
      buffer &= (1 << bits) - 1;
    }
  }
  if (position !== 16 || bits !== 2 || buffer !== 0) {
    throw new SyncCoreError('INVALID_CREDENTIAL', '恢复凭据编码不合法');
  }
  const expected = await credentialChecksum(secret);
  const actual = (values[26] << 5) | values[27];
  if (expected !== actual) throw new SyncCoreError('INVALID_CREDENTIAL', '恢复凭据校验失败');
  return { secret, displayForm: await formatRecoveryCredential(secret) };
}

export async function deriveKek(credentialSecret, salt, iterations = PBKDF2_ITERATIONS) {
  const secretBytes = asBytes(credentialSecret);
  if (secretBytes.length !== 16) throw new SyncCoreError('INVALID_CREDENTIAL', '恢复凭据熵必须为 16 字节');
  const saltBytes = asBytes(salt);
  if (saltBytes.length < 8 || saltBytes.length > 64) throw new SyncCoreError('INVALID_ENVELOPE', 'PBKDF2 salt 长度不合法');
  if (!Number.isInteger(iterations) || iterations < 100000 || iterations > 2000000) {
    throw new SyncCoreError('INVALID_ENVELOPE', 'PBKDF2 迭代次数越界');
  }
  const subtle = getCrypto().subtle;
  const key = await subtle.importKey('raw', secretBytes, 'PBKDF2', false, ['deriveBits']);
  const bits = await subtle.deriveBits({ name: 'PBKDF2', hash: 'SHA-256', salt: saltBytes, iterations }, key, 256);
  return new Uint8Array(bits);
}

export async function deriveSyncKey(wmk, workspaceId, keyVersion) {
  const ikm = asBytes(wmk);
  if (ikm.length !== 32) throw new SyncCoreError('INVALID_WMK', '工作区主密钥必须为 32 字节');
  if (!isUuid(workspaceId)) throw new SyncCoreError('INVALID_WORKSPACE', 'workspaceId 必须是 UUID');
  if (!Number.isInteger(keyVersion) || keyVersion < 1 || keyVersion > 1000000) {
    throw new SyncCoreError('INVALID_KEY_VERSION', 'keyVersion 不合法');
  }
  const subtle = getCrypto().subtle;
  const key = await subtle.importKey('raw', ikm, 'HKDF', false, ['deriveBits']);
  const bits = await subtle.deriveBits({
    name: 'HKDF',
    hash: 'SHA-256',
    salt: utf8Encode(SYNC_KEY_KDF_SALT),
    info: utf8Encode('workspaceId=' + workspaceId + ';keyVersion=' + keyVersion)
  }, key, 256);
  return new Uint8Array(bits);
}

async function importAesKey(rawKey, usages) {
  return getCrypto().subtle.importKey('raw', asBytes(rawKey), { name: 'AES-GCM' }, false, usages);
}

export function envelopeAadText(input) {
  return ENVELOPE_AAD_PREFIX + '|' + input.workspaceId + '|' + input.keyVersion + '|' + input.envelopeId + '|' + input.saltB64;
}

export function parseKeyEnvelope(input) {
  let raw = input;
  if (typeof raw === 'string') {
    try { raw = JSON.parse(raw); } catch (error) { throw new SyncCoreError('INVALID_ENVELOPE', 'KEY_ENVELOPE 不是合法 JSON'); }
  }
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) throw new SyncCoreError('INVALID_ENVELOPE', 'KEY_ENVELOPE 结构不合法');
  if (Number(raw.v) !== 1) throw new SyncCoreError('UNSUPPORTED_ENVELOPE', '不支持的密钥信封版本');
  if (raw.alg !== RECORD_ALG) throw new SyncCoreError('UNSUPPORTED_ENVELOPE', '不支持的密钥信封算法');
  if (raw.kdf !== ENVELOPE_KDF) throw new SyncCoreError('UNSUPPORTED_ENVELOPE', '不支持的密钥派生算法');
  if (Number(raw.iterations) !== PBKDF2_ITERATIONS) throw new SyncCoreError('UNSUPPORTED_ENVELOPE', 'PBKDF2 迭代次数必须为 210000');
  if (!isUuid(raw.workspaceId)) throw new SyncCoreError('INVALID_ENVELOPE', '信封 workspaceId 不合法');
  if (!Number.isInteger(raw.keyVersion) || raw.keyVersion < 1 || raw.keyVersion > 1000000) {
    throw new SyncCoreError('INVALID_ENVELOPE', '信封 keyVersion 不合法');
  }
  if (typeof raw.envelopeId !== 'string' || raw.envelopeId.length < 1 || raw.envelopeId.length > 128 || raw.envelopeId.includes('|')) {
    throw new SyncCoreError('INVALID_ENVELOPE', '信封 envelopeId 不合法');
  }
  if (typeof raw.salt !== 'string' || typeof raw.nonce !== 'string' || typeof raw.ciphertext !== 'string' || typeof raw.aad !== 'string') {
    throw new SyncCoreError('INVALID_ENVELOPE', '信封字段类型不合法');
  }
  const saltBytes = base64ToBytes(raw.salt);
  const nonceBytes = base64ToBytes(raw.nonce);
  const ciphertextBytes = base64ToBytes(raw.ciphertext);
  const aadBytes = base64ToBytes(raw.aad);
  if (saltBytes.length !== 16) throw new SyncCoreError('INVALID_ENVELOPE', '信封 salt 必须为 16 字节');
  if (nonceBytes.length !== 12) throw new SyncCoreError('INVALID_ENVELOPE', '信封 nonce 必须为 12 字节');
  if (ciphertextBytes.length < 17) throw new SyncCoreError('INVALID_ENVELOPE', '信封 ciphertext 长度不合法');
  if (aadBytes.length < 1 || aadBytes.length > 512) throw new SyncCoreError('INVALID_ENVELOPE', '信封 aad 长度不合法');
  const expectedAad = utf8Encode(envelopeAadText({ workspaceId: raw.workspaceId, keyVersion: raw.keyVersion, envelopeId: raw.envelopeId, saltB64: raw.salt }));
  let same = expectedAad.length === aadBytes.length;
  if (same) { for (let index = 0; index < expectedAad.length; index += 1) { if (expectedAad[index] !== aadBytes[index]) { same = false; break; } } }
  if (!same) throw new SyncCoreError('INVALID_ENVELOPE', '信封 AAD 校验失败');
  return {
    v: 1, alg: RECORD_ALG, kdf: ENVELOPE_KDF, iterations: PBKDF2_ITERATIONS,
    envelopeId: raw.envelopeId, workspaceId: raw.workspaceId, keyVersion: raw.keyVersion,
    salt: raw.salt, nonce: raw.nonce, ciphertext: raw.ciphertext, aad: raw.aad,
    saltBytes, nonceBytes, ciphertextBytes, aadBytes, expectedAad
  };
}

export async function decryptKeyEnvelope(envelopeInput, credentialSecret, options = {}) {
  const envelope = parseKeyEnvelope(envelopeInput);
  if (options.expectedWorkspaceId && envelope.workspaceId !== options.expectedWorkspaceId) {
    throw new SyncCoreError('WORKSPACE_MISMATCH', '密钥信封不属于当前工作区');
  }
  const kek = await deriveKek(credentialSecret, envelope.saltBytes, envelope.iterations);
  let plaintextBytes;
  try {
    const key = await importAesKey(kek, ['decrypt']);
    plaintextBytes = new Uint8Array(await getCrypto().subtle.decrypt({
      name: 'AES-GCM', iv: envelope.nonceBytes, additionalData: envelope.expectedAad, tagLength: 128
    }, key, envelope.ciphertextBytes));
  } catch (error) {
    throw new SyncCoreError('INVALID_CREDENTIAL', '恢复凭据不正确或密钥信封已损坏');
  }
  let plaintext;
  try { plaintext = JSON.parse(utf8Decode(plaintextBytes)); } catch (error) {
    throw new SyncCoreError('INVALID_ENVELOPE', '密钥信封明文不合法');
  }
  if (!plaintext || plaintext.format !== SYNC_KEY_FORMAT) throw new SyncCoreError('UNSUPPORTED_ENVELOPE', '不支持的同步密钥格式');
  if (plaintext.workspaceId !== envelope.workspaceId) throw new SyncCoreError('INVALID_ENVELOPE', '密钥信封工作区不匹配');
  if (Number(plaintext.keyVersion) !== envelope.keyVersion) throw new SyncCoreError('INVALID_ENVELOPE', '密钥信封版本不匹配');
  const syncKey = base64ToBytes(String(plaintext.syncKey || ''));
  if (syncKey.length !== 32) throw new SyncCoreError('INVALID_ENVELOPE', 'syncKey 必须为 32 字节');
  return {
    syncKey, workspaceId: envelope.workspaceId, keyVersion: envelope.keyVersion,
    envelopeId: envelope.envelopeId, iterations: envelope.iterations
  };
}

export async function encryptKeyEnvelope(input) {
  const syncKey = asBytes(input.syncKey);
  if (syncKey.length !== 32) throw new SyncCoreError('INVALID_ARGUMENT', 'syncKey 必须为 32 字节');
  if (!isUuid(input.workspaceId)) throw new SyncCoreError('INVALID_WORKSPACE', 'workspaceId 必须是 UUID');
  if (!Number.isInteger(input.keyVersion) || input.keyVersion < 1) throw new SyncCoreError('INVALID_KEY_VERSION', 'keyVersion 不合法');
  if (typeof input.envelopeId !== 'string' || !input.envelopeId || input.envelopeId.includes('|')) {
    throw new SyncCoreError('INVALID_ARGUMENT', 'envelopeId 不合法');
  }
  const salt = input.salt ? asBytes(input.salt) : randomBytes(16);
  const nonce = input.nonce ? asBytes(input.nonce) : randomBytes(12);
  if (salt.length !== 16) throw new SyncCoreError('INVALID_ARGUMENT', 'salt 必须为 16 字节');
  if (nonce.length !== 12) throw new SyncCoreError('INVALID_ARGUMENT', 'nonce 必须为 12 字节');
  const saltB64 = bytesToBase64(salt);
  const aadText = envelopeAadText({ workspaceId: input.workspaceId, keyVersion: input.keyVersion, envelopeId: input.envelopeId, saltB64 });
  const plaintextText = canonicalJson({
    format: SYNC_KEY_FORMAT, workspaceId: input.workspaceId, keyVersion: input.keyVersion, syncKey: bytesToBase64(syncKey)
  });
  const kek = await deriveKek(input.credentialSecret, salt, PBKDF2_ITERATIONS);
  const key = await importAesKey(kek, ['encrypt']);
  const ciphertext = new Uint8Array(await getCrypto().subtle.encrypt({
    name: 'AES-GCM', iv: nonce, additionalData: utf8Encode(aadText), tagLength: 128
  }, key, utf8Encode(plaintextText)));
  return {
    v: 1, alg: RECORD_ALG, kdf: ENVELOPE_KDF, iterations: PBKDF2_ITERATIONS,
    envelopeId: input.envelopeId, workspaceId: input.workspaceId, keyVersion: input.keyVersion,
    salt: saltB64, nonce: bytesToBase64(nonce), ciphertext: bytesToBase64(ciphertext), aad: bytesToBase64(utf8Encode(aadText))
  };
}

function assertEntity(entityType, entityId, revision, keyVersion) {
  if (ENTITY_TYPES.indexOf(entityType) < 0) throw new SyncCoreError('INVALID_RECORD', 'entityType 不合法');
  if (typeof entityId !== 'string' || entityId.length < 1 || entityId.length > 255 || entityId.includes('|')) {
    throw new SyncCoreError('INVALID_RECORD', 'entityId 不合法');
  }
  if (!Number.isInteger(revision) || revision < 1 || revision > 1000000) throw new SyncCoreError('INVALID_RECORD', 'revision 不合法');
  if (!Number.isInteger(keyVersion) || keyVersion < 1 || keyVersion > 1000000) throw new SyncCoreError('INVALID_RECORD', 'keyVersion 不合法');
}

export function recordAad(input) {
  assertEntity(input.entityType, input.entityId, input.revision, input.keyVersion);
  if (!isUuid(input.workspaceId)) throw new SyncCoreError('INVALID_WORKSPACE', 'workspaceId 必须是 UUID');
  return RECORD_AAD_PREFIX + '|' + input.workspaceId + '|' + input.entityType + '|' + input.entityId + '|' + input.revision + '|' + input.keyVersion;
}

export function parseRecordPayload(payload) {
  if (typeof payload !== 'string' || payload.length === 0) throw new SyncCoreError('INVALID_RECORD', '记录 payload 为空');
  let envelope;
  try { envelope = JSON.parse(utf8Decode(base64ToBytes(payload))); } catch (error) {
    throw new SyncCoreError('INVALID_RECORD', '记录 payload 不是合法 Base64 JSON');
  }
  if (!envelope || typeof envelope !== 'object' || Array.isArray(envelope)) throw new SyncCoreError('INVALID_RECORD', '记录信封结构不合法');
  if (Number(envelope.v) !== 1) throw new SyncCoreError('UNSUPPORTED_RECORD', '不支持的记录版本');
  if (envelope.alg !== RECORD_ALG) throw new SyncCoreError('UNSUPPORTED_RECORD', '不支持的记录算法');
  if (!Number.isInteger(envelope.keyVersion) || envelope.keyVersion < 1 || envelope.keyVersion > 1000000) {
    throw new SyncCoreError('INVALID_RECORD', '记录 keyVersion 不合法');
  }
  if (typeof envelope.nonce !== 'string' || typeof envelope.ciphertext !== 'string') throw new SyncCoreError('INVALID_RECORD', '记录字段类型不合法');
  const nonceBytes = base64ToBytes(envelope.nonce);
  const ciphertextBytes = base64ToBytes(envelope.ciphertext);
  if (nonceBytes.length !== 12) throw new SyncCoreError('INVALID_RECORD', '记录 nonce 必须为 12 字节');
  if (ciphertextBytes.length < 17) throw new SyncCoreError('INVALID_RECORD', '记录 ciphertext 长度不合法');
  return { envelope, keyVersion: envelope.keyVersion, nonceBytes, ciphertextBytes };
}

export async function encryptRecord(input) {
  const syncKey = asBytes(input.syncKey);
  if (syncKey.length !== 32) throw new SyncCoreError('INVALID_ARGUMENT', 'syncKey 必须为 32 字节');
  assertEntity(input.entityType, input.entityId, input.revision, input.keyVersion);
  if (!isUuid(input.workspaceId)) throw new SyncCoreError('INVALID_WORKSPACE', 'workspaceId 必须是 UUID');
  const plaintextText = typeof input.plaintextText === 'string' ? input.plaintextText : canonicalJson(input.plaintext);
  const nonce = input.nonce ? asBytes(input.nonce) : randomBytes(12);
  if (nonce.length !== 12) throw new SyncCoreError('INVALID_ARGUMENT', 'nonce 必须为 12 字节');
  const aadText = recordAad(input);
  const key = await importAesKey(syncKey, ['encrypt']);
  const ciphertext = new Uint8Array(await getCrypto().subtle.encrypt({
    name: 'AES-GCM', iv: nonce, additionalData: utf8Encode(aadText), tagLength: 128
  }, key, utf8Encode(plaintextText)));
  const envelope = { v: 1, alg: RECORD_ALG, keyVersion: input.keyVersion, nonce: bytesToBase64(nonce), ciphertext: bytesToBase64(ciphertext) };
  const payload = bytesToBase64(utf8Encode(canonicalJson(envelope)));
  if (payload.length > MAX_PAYLOAD_CHARS) throw new SyncCoreError('PAYLOAD_TOO_LARGE', '记录 payload 超过 262144 字符');
  return { payload, ciphertextB64: envelope.ciphertext, nonceB64: envelope.nonce, plaintextText, sha256: await sha256Hex(payload), keyVersion: input.keyVersion };
}

export async function decryptRecord(payload, input) {
  const parsed = parseRecordPayload(payload);
  const aadText = recordAad({
    workspaceId: input.workspaceId, entityType: input.entityType, entityId: input.entityId,
    revision: input.revision, keyVersion: parsed.keyVersion
  });
  let plaintextBytes;
  try {
    const key = await importAesKey(input.syncKey, ['decrypt']);
    plaintextBytes = new Uint8Array(await getCrypto().subtle.decrypt({
      name: 'AES-GCM', iv: parsed.nonceBytes, additionalData: utf8Encode(aadText), tagLength: 128
    }, key, parsed.ciphertextBytes));
  } catch (error) {
    throw new SyncCoreError('DECRYPT_FAILED', '记录解密失败（AAD 不匹配或密钥不正确）', error);
  }
  let text;
  try { text = utf8Decode(plaintextBytes); } catch (error) { throw new SyncCoreError('INVALID_RECORD', '记录明文不是 UTF-8', error); }
  let json;
  try { json = JSON.parse(text); } catch (error) { throw new SyncCoreError('INVALID_RECORD', '记录明文不是合法 JSON', error); }
  return { json, text, keyVersion: parsed.keyVersion, envelope: parsed.envelope, sha256: await sha256Hex(payload) };
}

export async function encryptSessionRecord(input) {
  const session = input.session;
  if (!session || typeof session !== 'object') throw new SyncCoreError('INVALID_SESSION', 'SESSION 不能为空');
  const sessionUuid = requiredText(session.sessionUuid, 'sessionUuid');
  const plaintextText = serializeSession(session);
  const result = await encryptRecord({
    syncKey: input.syncKey, workspaceId: input.workspaceId, entityType: 'SESSION', entityId: sessionUuid,
    revision: 1, keyVersion: input.keyVersion, plaintextText, nonce: input.nonce
  });
  return Object.assign({}, result, { plaintext: session, plaintextText });
}

export async function decryptSessionRecord(payload, input) {
  if (input.revision != null && Number(input.revision) !== 1) {
    throw new SyncCoreError('INVALID_SESSION', 'SESSION revision 必须为 1');
  }
  const result = await decryptRecord(payload, Object.assign({}, input, { entityType: 'SESSION', revision: 1 }));
  if (!result.json || result.json.format !== SESSION_FORMAT) throw new SyncCoreError('INVALID_SESSION', 'SESSION 格式不匹配');
  if (result.json.sessionUuid !== input.entityId) throw new SyncCoreError('INVALID_SESSION', 'SESSION sessionUuid 与 entityId 不匹配');
  return result;
}

export async function decryptScheduleRecord(payload, input) {
  const result = await decryptRecord(payload, Object.assign({}, input, { entityType: 'SCHEDULE' }));
  if (!result.json || result.json.format !== SCHEDULE_FORMAT) throw new SyncCoreError('INVALID_SCHEDULE', 'SCHEDULE 格式不匹配');
  if (result.json.workoutId !== input.entityId) throw new SyncCoreError('INVALID_SCHEDULE', 'SCHEDULE workoutId 与 entityId 不匹配');
  return result;
}

export function canonicalJson(value) {
  return serializeJsonValue(value);
}

function serializeJsonValue(value) {
  if (value === null) return 'null';
  const type = typeof value;
  if (type === 'string') return JSON.stringify(value);
  if (type === 'number') {
    if (!Number.isFinite(value)) throw new SyncCoreError('INVALID_JSON', 'JSON 数字必须是有限值');
    return String(value);
  }
  if (type === 'boolean') return value ? 'true' : 'false';
  if (Array.isArray(value)) return '[' + value.map(serializeJsonValue).join(',') + ']';
  if (type === 'object') {
    const keys = Object.keys(value).filter((key) => value[key] !== undefined);
    return '{' + keys.map((key) => JSON.stringify(key) + ':' + serializeJsonValue(value[key])).join(',') + '}';
  }
  throw new SyncCoreError('INVALID_JSON', '无法序列化的 JSON 值');
}

function requiredText(value, field) {
  if (typeof value !== 'string' || value.length === 0) throw new SyncCoreError('INVALID_SESSION', field + ' 必须是非空字符串');
  return value;
}

function optionalText(value) {
  return value === null || value === undefined ? 'null' : JSON.stringify(String(value));
}

function intText(value, field, nullable) {
  if (value === null || value === undefined) {
    if (nullable) return 'null';
    throw new SyncCoreError('INVALID_SESSION', field + ' 必须是整数');
  }
  const number = Number(value);
  if (!Number.isInteger(number)) throw new SyncCoreError('INVALID_SESSION', field + ' 必须是整数');
  return String(number);
}

function numberText(value, field, nullable) {
  if (value === null || value === undefined) {
    if (nullable) return 'null';
    throw new SyncCoreError('INVALID_SESSION', field + ' 必须是数字');
  }
  const number = Number(value);
  if (!Number.isFinite(number)) throw new SyncCoreError('INVALID_SESSION', field + ' 必须是数字');
  return String(number);
}

function boolText(value) { return value === true ? 'true' : 'false'; }

function weightText(value) {
  const number = Number(value);
  if (!Number.isFinite(number)) throw new SyncCoreError('INVALID_SESSION', 'weightKg 必须是数字');
  const rounded = Math.round(number * 1000) / 1000;
  if (Number.isInteger(rounded)) return rounded.toFixed(1);
  let text = String(rounded);
  if (text.includes('e') || text.includes('E')) {
    text = rounded.toFixed(6).replace(/0+$/, '').replace(/[.]$/, '');
  }
  return text;
}

export function serializeSession(session) {
  if (!session || typeof session !== 'object') throw new SyncCoreError('INVALID_SESSION', 'SESSION 不能为空');
  if (session.format !== undefined && session.format !== SESSION_FORMAT) throw new SyncCoreError('INVALID_SESSION', 'SESSION format 不匹配');
  const parts = [];
  parts.push('"format":' + JSON.stringify(SESSION_FORMAT));
  parts.push('"sessionUuid":' + JSON.stringify(requiredText(session.sessionUuid, 'sessionUuid')));
  parts.push('"clientId":' + JSON.stringify(requiredText(session.clientId, 'clientId')));
  parts.push('"sessionDate":' + JSON.stringify(requiredText(session.sessionDate, 'sessionDate')));
  parts.push('"planName":' + optionalText(session.planName));
  parts.push('"workoutUuid":' + optionalText(session.workoutUuid));
  parts.push('"sourcePlannedDate":' + optionalText(session.sourcePlannedDate));
  parts.push('"prescriptionRevision":' + intText(session.prescriptionRevision, 'prescriptionRevision', true));
  parts.push('"title":' + optionalText(session.title));
  parts.push('"startedAt":' + optionalText(session.startedAt));
  parts.push('"endedAt":' + optionalText(session.endedAt));
  parts.push('"zoneId":' + optionalText(session.zoneId));
  parts.push('"deviceId":' + optionalText(session.deviceId));
  parts.push('"createdAt":' + optionalText(session.createdAt));
  const exercises = Array.isArray(session.exercises) ? session.exercises : [];
  const exerciseParts = exercises.map((exercise) => {
    if (!exercise || typeof exercise !== 'object') throw new SyncCoreError('INVALID_SESSION', 'exercise 结构不合法');
    const sets = Array.isArray(exercise.sets) ? exercise.sets : [];
    const setParts = sets.map((set) => {
      if (!set || typeof set !== 'object') throw new SyncCoreError('INVALID_SESSION', 'set 结构不合法');
      return '{' + [
        '"setUuid":' + JSON.stringify(requiredText(set.setUuid, 'setUuid')),
        '"clientId":' + JSON.stringify(requiredText(set.clientId, 'clientId')),
        '"revision":' + intText(set.revision === undefined ? 1 : set.revision, 'revision'),
        '"weightKg":' + weightText(set.weightKg),
        '"reps":' + intText(set.reps, 'reps'),
        '"completed":' + boolText(set.completed),
        '"completedAt":' + optionalText(set.completedAt),
        '"rpe":' + numberText(set.rpe, 'rpe', true),
        '"rir":' + numberText(set.rir, 'rir', true),
        '"warmup":' + boolText(set.warmup),
        '"failed":' + boolText(set.failed),
        '"restSeconds":' + intText(set.restSeconds, 'restSeconds', true)
      ].join(',') + '}';
    });
    return '{"exerciseId":' + intText(exercise.exerciseId, 'exerciseId') + ',"name":' + JSON.stringify(requiredText(exercise.name, 'name')) + ',"sets":[' + setParts.join(',') + ']}';
  });
  parts.push('"exercises":[' + exerciseParts.join(',') + ']');
  return '{' + parts.join(',') + '}';
}

const FASyncCore = {
  SyncCoreError, PBKDF2_ITERATIONS, SESSION_FORMAT, SCHEDULE_FORMAT, SYNC_KEY_FORMAT,
  RECORD_ALG, ENVELOPE_KDF, ENTITY_TYPES, MAX_PAYLOAD_CHARS,
  asBytes, randomBytes, randomUuid, bytesToHex, hexToBytes, bytesToBase64, base64ToBytes,
  utf8Encode, utf8Decode, sha256Bytes, sha256Hex, deterministicUuid,
  parseRecoveryCredential, formatRecoveryCredential,
  deriveKek, deriveSyncKey, parseKeyEnvelope, decryptKeyEnvelope, encryptKeyEnvelope, envelopeAadText,
  recordAad, parseRecordPayload, encryptRecord, decryptRecord,
  encryptSessionRecord, decryptSessionRecord, decryptScheduleRecord,
  canonicalJson, serializeSession, isUuid
};
if (typeof window !== 'undefined') { window.FASyncCore = FASyncCore; }
export default FASyncCore;