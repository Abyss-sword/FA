import fs from 'node:fs';
import fsp from 'node:fs/promises';
import path from 'node:path';
import crypto from 'node:crypto';

/**
 * Release catalog for the public download page.
 *
 * The server never trusts a checked-in link: it resolves every artifact inside
 * FITNESSANALYZER_RELEASES_DIR, verifies its size and recomputes SHA-256 before
 * exposing a download URL. A missing directory or a failed hash is an explicit
 * unavailable state, never a fake download.
 */
export const RELEASE_FILE_EXTENSIONS = new Set(['.exe', '.msi', '.zip', '.jar']);
export const RELEASE_MANIFEST_NAME = 'releases.json';
const IGNORED_NAMES = new Set([
  RELEASE_MANIFEST_NAME, 'SHA256SUMS.txt', 'BUILD_INFO.txt', 'RELEASE_NOTES.md', 'README.txt'
]);

let cache = null;

function now() { return Date.now(); }

function sha256Text(value) {
  return crypto.createHash('sha256').update(String(value)).digest('hex');
}

export function isSafeReleaseId(value) {
  return typeof value === 'string' && /^[A-Za-z0-9][A-Za-z0-9._-]{0,119}$/.test(value);
}

function slugify(value) {
  const slug = String(value || '').toLowerCase().replace(/[^a-z0-9._-]+/g, '-').replace(/^-+|-+$/g, '');
  return slug.slice(0, 80) || 'release';
}

function parseVersion(fileName, fallback) {
  const match = /(\d+\.\d+\.\d+(?:-[A-Za-z0-9.]+)?)/.exec(String(fileName || ''));
  return match ? match[1] : (fallback || '0.0.0');
}

function parseChannel(version, raw) {
  if (typeof raw === 'string' && /^[a-z][a-z0-9-]{0,20}$/i.test(raw.trim())) return raw.trim().toLowerCase();
  return /-(alpha|beta|rc|dev)/i.test(String(version)) ? version.split('-')[1].toLowerCase() : 'stable';
}

function inferKind(fileName) {
  const name = String(fileName || '').toLowerCase();
  if (name.endsWith('.msi')) return 'msi';
  if (name.endsWith('.exe')) return 'installer';
  if (name.endsWith('.jar')) return name.includes('source') ? 'source-jar' : 'jar';
  if (name.endsWith('.zip')) {
    if (name.includes('source')) return 'source';
    if (name.includes('portable') || name.includes('windows') || name.includes('win')) return 'portable';
    return 'zip';
  }
  return 'binary';
}

function kindLabel(kind) {
  return ({
    msi: 'Windows 安装包（MSI）',
    installer: 'Windows 安装程序',
    portable: 'Windows 便携版（ZIP）',
    zip: '压缩包',
    jar: '可执行 JAR',
    'source-jar': '源代码 JAR',
    source: '源代码包',
    binary: '二进制文件'
  })[kind] || '文件';
}

function compareVersions(a, b) {
  const split = (value) => String(value).split(/[.-]/).map((part) => /^\d+$/.test(part) ? Number(part) : part.toLowerCase());
  const left = split(a);
  const right = split(b);
  for (let i = 0; i < Math.max(left.length, right.length); i += 1) {
    const l = left[i];
    const r = right[i];
    if (l === undefined) return 1;
    if (r === undefined) return -1;
    if (l === r) continue;
    if (typeof l === 'number' && typeof r === 'number') return r - l;
    return String(r).localeCompare(String(l));
  }
  return 0;
}

const KIND_PRIORITY = { msi: 0, installer: 1, portable: 2, zip: 3, jar: 4, source: 9, 'source-jar': 10, binary: 8 };

export async function sha256File(filePath) {
  const hash = crypto.createHash('sha256');
  const stream = fs.createReadStream(filePath);
  for await (const chunk of stream) hash.update(chunk);
  return hash.digest('hex');
}

export function parseSha256Sums(text) {
  const result = new Map();
  for (const rawLine of String(text || '').split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#')) continue;
    const match = /^([a-f0-9]{64})\s+\*?(.+)$/i.exec(line);
    if (!match) continue;
    result.set(path.basename(match[2].trim()), match[1].toLowerCase());
  }
  return result;
}

async function readOptionalJson(filePath) {
  try {
    const text = await fsp.readFile(filePath, 'utf8');
    const value = JSON.parse(text);
    return value && typeof value === 'object' ? value : null;
  } catch (error) {
    if (error && (error.code === 'ENOENT' || error.code === 'ENOTDIR')) return null;
    return { __invalid: true, __message: error && error.message ? String(error.message).slice(0, 200) : 'invalid JSON' };
  }
}

function normalizeNotes(value) {
  if (!Array.isArray(value)) return [];
  return value
    .filter((item) => typeof item === 'string')
    .map((item) => item.trim().slice(0, 500))
    .filter(Boolean)
    .slice(0, 30);
}

function normalizeDeclaredEntry(raw, index) {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const fileName = typeof raw.fileName === 'string' ? raw.fileName.trim() : '';
  if (!fileName || fileName !== path.basename(fileName) || fileName.startsWith('.')) return null;
  const version = typeof raw.version === 'string' && raw.version.trim() ? raw.version.trim().slice(0, 40) : parseVersion(fileName, '0.0.0');
  const kind = typeof raw.kind === 'string' ? raw.kind : inferKind(fileName);
  const id = isSafeReleaseId(raw.id) ? raw.id : slugify(version + '-' + kind);
  const sha256 = typeof raw.sha256 === 'string' && /^[a-f0-9]{64}$/i.test(raw.sha256.trim()) ? raw.sha256.trim().toLowerCase() : null;
  const sizeBytes = Number.isInteger(raw.sizeBytes) && raw.sizeBytes >= 0 ? raw.sizeBytes : null;
  const releaseDate = typeof raw.releaseDate === 'string' && /^\d{4}-\d{2}-\d{2}/.test(raw.releaseDate) ? raw.releaseDate.slice(0, 10) : null;
  return {
    index,
    id,
    version,
    channel: parseChannel(version, raw.channel),
    kind,
    kindLabel: kindLabel(kind),
    fileName,
    declaredSha256: sha256,
    declaredSizeBytes: sizeBytes,
    releaseDate,
    notes: normalizeNotes(raw.notes),
    minOs: typeof raw.minOs === 'string' ? raw.minOs.slice(0, 80) : null,
    primaryHint: raw.primary === true
  };
}

async function listReleaseFiles(dir) {
  const entries = await fsp.readdir(dir, { withFileTypes: true });
  const files = [];
  for (const entry of entries) {
    if (!entry.isFile()) continue;
    if (entry.name.startsWith('.') || IGNORED_NAMES.has(entry.name)) continue;
    if (!RELEASE_FILE_EXTENSIONS.has(path.extname(entry.name).toLowerCase())) continue;
    files.push(entry.name);
  }
  return files.sort();
}

async function buildArtifact(declared, baseDir, sums) {
  const filePath = path.join(baseDir, declared.fileName);
  const artifact = {
    id: declared.id,
    version: declared.version,
    channel: declared.channel,
    kind: declared.kind,
    kindLabel: declared.kindLabel,
    fileName: declared.fileName,
    releaseDate: declared.releaseDate,
    notes: declared.notes,
    minOs: declared.minOs,
    available: false,
    reason: null,
    sizeBytes: null,
    sha256: null,
    downloadPath: null
  };
  let stat;
  try {
    stat = await fsp.stat(filePath);
  } catch {
    artifact.reason = 'file_missing';
    return artifact;
  }
  if (!stat.isFile() || stat.size <= 0) {
    artifact.reason = 'file_invalid';
    return artifact;
  }
  artifact.sizeBytes = stat.size;
  artifact.mtimeMs = stat.mtimeMs;
  if (declared.declaredSizeBytes !== null && declared.declaredSizeBytes !== stat.size) {
    artifact.reason = 'size_mismatch';
    return artifact;
  }
  const computed = await sha256File(filePath);
  artifact.sha256 = computed;
  const expected = declared.declaredSha256 || (sums && sums.get(declared.fileName)) || null;
  if (expected && expected !== computed) {
    artifact.reason = 'sha256_mismatch';
    return artifact;
  }
  artifact.available = true;
  artifact.downloadPath = '/download/' + encodeURIComponent(artifact.id);
  return artifact;
}

function assignUniqueIds(artifacts) {
  const seen = new Map();
  for (const artifact of artifacts) {
    const count = seen.get(artifact.id) || 0;
    seen.set(artifact.id, count + 1);
    if (count > 0) artifact.id = artifact.id + '-' + (count + 1);
  }
  return artifacts;
}

function pickPrimary(artifacts) {
  const available = artifacts.filter((item) => item.available);
  if (available.length === 0) return null;
  const sorted = available.slice().sort((a, b) => {
    const kind = (KIND_PRIORITY[a.kind] ?? 7) - (KIND_PRIORITY[b.kind] ?? 7);
    if (kind !== 0) return kind;
    const hint = Number(b.primaryHint) - Number(a.primaryHint);
    if (hint !== 0) return hint;
    return compareVersions(a.version, b.version);
  });
  return sorted[0];
}

function emptyResult(reason, details) {
  return {
    configured: Boolean(details && details.configured),
    status: reason,
    message: details && details.message ? details.message : null,
    generatedAt: new Date().toISOString(),
    releases: [],
    latest: null,
    primary: null,
    counts: { total: 0, available: 0, unavailable: 0 }
  };
}

async function computeCatalog(config) {
  const dir = config.releasesDir;
  let dirStat;
  try {
    dirStat = await fsp.stat(dir);
  } catch {
    return emptyResult('not_configured', {
      configured: false,
      message: '当前构建未配置制品：发行目录不存在。管理员需设置 FITNESSANALYZER_RELEASES_DIR 并放入已校验的安装包。'
    });
  }
  if (!dirStat.isDirectory()) {
    return emptyResult('not_configured', { configured: false, message: 'FITNESSANALYZER_RELEASES_DIR 不是目录。' });
  }

  let manifest = await readOptionalJson(config.releasesManifest);
  let manifestError = null;
  if (manifest && manifest.__invalid) {
    manifestError = manifest.__message;
    manifest = null;
  }
  let declared = [];
  let authoritative = false;
  if (manifest && Array.isArray(manifest.releases)) {
    authoritative = true;
    declared = manifest.releases.map((entry, index) => normalizeDeclaredEntry(entry, index)).filter(Boolean);
  } else if (!manifest) {
    const overlay = await readOptionalJson(config.websiteReleasesManifest);
    if (overlay && !overlay.__invalid && Array.isArray(overlay.releases)) {
      declared = overlay.releases.map((entry, index) => normalizeDeclaredEntry(entry, index)).filter(Boolean);
    }
  }

  const files = await listReleaseFiles(dir);
  const declaredNames = new Set(declared.map((entry) => entry.fileName));
  if (!authoritative) {
    for (const fileName of files) {
      if (declaredNames.has(fileName)) continue;
      const version = parseVersion(fileName, '0.0.0');
      const kind = inferKind(fileName);
      declared.push(normalizeDeclaredEntry({ fileName, version, kind }, declared.length));
    }
  }

  let sums = new Map();
  try {
    sums = parseSha256Sums(await fsp.readFile(path.join(dir, 'SHA256SUMS.txt'), 'utf8'));
  } catch { /* optional checksum file */ }

  const artifacts = [];
  for (const entry of declared) {
    if (!entry) continue;
    const artifact = await buildArtifact(entry, dir, sums);
    // The checked-in overlay only describes expected files. A missing file is
    // not a public release entry; an authoritative releases.json in the release
    // directory may keep it visible so operators can see the mismatch.
    if (!authoritative && artifact.reason === 'file_missing') continue;
    if (!entry.releaseDate) {
      try {
        const stat = await fsp.stat(path.join(dir, entry.fileName));
        artifact.releaseDate = new Date(stat.mtimeMs).toISOString().slice(0, 10);
      } catch { /* missing file already marked unavailable */ }
    }
    artifact.primaryHint = entry.primaryHint;
    artifacts.push(artifact);
  }

  assignUniqueIds(artifacts);
  const sorted = artifacts.sort((a, b) => {
    const version = compareVersions(a.version, b.version);
    if (version !== 0) return version;
    return (KIND_PRIORITY[a.kind] ?? 7) - (KIND_PRIORITY[b.kind] ?? 7);
  });
  const available = sorted.filter((item) => item.available);
  const primary = pickPrimary(sorted);
  const latestVersion = available.length > 0 ? available.slice().sort((a, b) => compareVersions(a.version, b.version))[0].version : null;
  const publicArtifacts = sorted.map((artifact) => ({
    id: artifact.id,
    version: artifact.version,
    channel: artifact.channel,
    kind: artifact.kind,
    kindLabel: artifact.kindLabel,
    fileName: artifact.fileName,
    releaseDate: artifact.releaseDate,
    notes: artifact.notes,
    minOs: artifact.minOs,
    available: artifact.available,
    reason: artifact.reason,
    reasonText: artifact.available ? null : ({
      file_missing: '清单已声明该制品，但发行目录中不存在该文件。',
      file_invalid: '文件为空或不是普通文件。',
      size_mismatch: '文件大小与清单不一致，已阻止下载。',
      sha256_mismatch: 'SHA-256 复算与清单/校验文件不一致，已阻止下载。'
    })[artifact.reason] || '制品不可用。',
    sizeBytes: artifact.sizeBytes,
    sha256: artifact.sha256,
    mtimeMs: artifact.mtimeMs || null,
    downloadPath: artifact.downloadPath
  }));
  const status = publicArtifacts.length === 0 ? 'no_artifacts' : (available.length === 0 ? 'all_unavailable' : 'ok');
  return {
    configured: true,
    status,
    message: status === 'ok'
      ? null
      : (status === 'no_artifacts'
        ? '当前构建未配置制品：发行目录中没有可识别的安装包。'
        : '清单中的制品均未通过存在性或完整性校验，已阻止下载。'),
    manifestError,
    generatedAt: new Date().toISOString(),
    releases: publicArtifacts,
    latest: primary ? { id: primary.id, version: primary.version, channel: primary.channel, kind: primary.kind, releaseDate: primary.releaseDate, fileName: primary.fileName } : null,
    primary: primary ? { id: primary.id, version: primary.version, channel: primary.channel, kind: primary.kind, downloadPath: primary.downloadPath } : null,
    counts: { total: publicArtifacts.length, available: available.length, unavailable: publicArtifacts.length - available.length }
  };
}

export async function getReleases(config, options = {}) {
  const cacheKey = [config.releasesDir, config.releasesManifest, config.websiteReleasesManifest].join('|');
  const ttl = Number.isFinite(config.releasesCacheTtlMs) ? config.releasesCacheTtlMs : 15000;
  if (!options.force && cache && cache.key === cacheKey && now() - cache.at < ttl) return cache.value;
  const value = await computeCatalog(config);
  cache = { key: cacheKey, at: now(), value };
  return value;
}

export function clearReleaseCache() { cache = null; }

export async function findRelease(config, releaseId, options = {}) {
  if (!isSafeReleaseId(releaseId)) return null;
  const catalog = await getReleases(config, options);
  return catalog.releases.find((item) => item.id === releaseId) || null;
}

export async function findLatestRelease(config, options = {}) {
  const catalog = await getReleases(config, options);
  if (!catalog.primary) return null;
  return catalog.releases.find((item) => item.id === catalog.primary.id) || null;
}

export function formatReleaseSize(sizeBytes) {
  if (!Number.isFinite(sizeBytes) || sizeBytes < 0) return '—';
  if (sizeBytes < 1024) return sizeBytes + ' B';
  const units = ['KB', 'MB', 'GB'];
  let value = sizeBytes / 1024;
  let unit = units[0];
  for (let i = 1; i < units.length && value >= 1024; i += 1) { value /= 1024; unit = units[i]; }
  return value.toFixed(value >= 100 ? 0 : 1) + ' ' + unit;
}
