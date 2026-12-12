import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import fsp from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import {
  getReleases,
  findRelease,
  findLatestRelease,
  formatReleaseSize,
  parseSha256Sums,
  sha256File,
  clearReleaseCache
} from '../lib/releases.mjs';

function sha(text) { return crypto.createHash('sha256').update(text).digest('hex'); }

async function fixture() {
  const root = await fsp.mkdtemp(path.join(os.tmpdir(), 'fa-releases-'));
  const releasesDir = path.join(root, 'releases');
  const websiteDir = path.join(root, 'website');
  await fsp.mkdir(releasesDir, { recursive: true });
  await fsp.mkdir(websiteDir, { recursive: true });
  return {
    root,
    releasesDir,
    websiteDir,
    config: {
      releasesDir,
      releasesManifest: path.join(releasesDir, 'releases.json'),
      websiteReleasesManifest: path.join(websiteDir, 'releases.json'),
      releasesCacheTtlMs: 0
    }
  };
}

async function writeManifest(dir, releases) {
  await fsp.writeFile(path.join(dir, 'releases.json'), JSON.stringify({ releases }), 'utf8');
}

test('release catalog reports a missing release directory as not configured', async () => {
  const { root, config } = await fixture();
  await fsp.rm(config.releasesDir, { recursive: true, force: true });
  clearReleaseCache();
  const catalog = await getReleases(config, { force: true });
  assert.equal(catalog.configured, false);
  assert.equal(catalog.status, 'not_configured');
  assert.equal(catalog.releases.length, 0);
  assert.equal(catalog.latest, null);
  assert.match(catalog.message, /未配置制品/);
  await fsp.rm(root, { recursive: true, force: true });
});

test('an empty release directory yields an explicit no_artifacts state', async () => {
  const { root, config } = await fixture();
  clearReleaseCache();
  const catalog = await getReleases(config, { force: true });
  assert.equal(catalog.configured, true);
  assert.equal(catalog.status, 'no_artifacts');
  assert.equal(catalog.counts.available, 0);
  assert.match(catalog.message, /没有可识别的安装包/);
  await fsp.rm(root, { recursive: true, force: true });
});

test('a manifest entry is only downloadable after existence, size and SHA-256 verification', async () => {
  const { root, releasesDir, config } = await fixture();
  const fileName = 'FitnessAnalyzer-3.5.0-portable-win-x64.zip';
  const bytes = Buffer.from('real artifact bytes for release test');
  await fsp.writeFile(path.join(releasesDir, fileName), bytes);
  await writeManifest(releasesDir, [{
    id: '3.5.0-portable',
    version: '3.5.0',
    channel: 'beta',
    kind: 'portable',
    fileName,
    sizeBytes: bytes.length,
    sha256: sha(bytes),
    releaseDate: '2026-12-07',
    notes: ['便携版']
  }]);
  clearReleaseCache();
  const catalog = await getReleases(config, { force: true });
  assert.equal(catalog.status, 'ok');
  assert.equal(catalog.counts.available, 1);
  assert.equal(catalog.releases[0].available, true);
  assert.equal(catalog.releases[0].sha256, sha(bytes));
  assert.equal(catalog.releases[0].downloadPath, '/download/3.5.0-portable');
  assert.deepEqual(catalog.releases[0].notes, ['便携版']);
  assert.equal(catalog.latest.version, '3.5.0');
  assert.equal((await findRelease(config, '3.5.0-portable')).fileName, fileName);
  assert.equal((await findLatestRelease(config)).id, '3.5.0-portable');
  assert.equal(await findRelease(config, '../etc/passwd'), null);
  await fsp.rm(root, { recursive: true, force: true });
});

test('a SHA-256 mismatch blocks download and is surfaced to the UI', async () => {
  const { root, releasesDir, config } = await fixture();
  const fileName = 'FitnessAnalyzer-3.5.0.msi';
  await fsp.writeFile(path.join(releasesDir, fileName), 'tampered');
  await writeManifest(releasesDir, [{
    id: '3.5.0-msi', version: '3.5.0', kind: 'msi', fileName,
    sha256: '0'.repeat(64)
  }]);
  clearReleaseCache();
  const catalog = await getReleases(config, { force: true });
  assert.equal(catalog.status, 'all_unavailable');
  assert.equal(catalog.counts.available, 0);
  assert.equal(catalog.releases[0].available, false);
  assert.equal(catalog.releases[0].reason, 'sha256_mismatch');
  assert.match(catalog.releases[0].reasonText, /SHA-256/);
  assert.equal(catalog.latest, null);
  assert.equal(await findLatestRelease(config), null);
  await fsp.rm(root, { recursive: true, force: true });
});

test('size mismatch and missing files are blocked', async () => {
  const { root, releasesDir, config } = await fixture();
  await fsp.writeFile(path.join(releasesDir, 'a.msi'), 'abc');
  await writeManifest(releasesDir, [
    { id: 'a', version: '3.5.0', kind: 'msi', fileName: 'a.msi', sizeBytes: 999 },
    { id: 'b', version: '3.5.0', kind: 'portable', fileName: 'b.zip' }
  ]);
  clearReleaseCache();
  const catalog = await getReleases(config, { force: true });
  assert.equal(catalog.status, 'all_unavailable');
  const a = catalog.releases.find((item) => item.id === 'a');
  const b = catalog.releases.find((item) => item.id === 'b');
  assert.equal(a.reason, 'size_mismatch');
  assert.equal(b.reason, 'file_missing');
  await fsp.rm(root, { recursive: true, force: true });
});

test('SHA256SUMS.txt is honoured when no releases manifest exists', async () => {
  const { root, releasesDir, config } = await fixture();
  const fileName = 'FitnessAnalyzer-3.4.0-dev-user.msi';
  const bytes = Buffer.from('old beta installer');
  await fsp.writeFile(path.join(releasesDir, fileName), bytes);
  await fsp.writeFile(path.join(releasesDir, 'SHA256SUMS.txt'), sha(bytes) + '  ' + fileName + '\n', 'utf8');
  clearReleaseCache();
  const catalog = await getReleases(config, { force: true });
  assert.equal(catalog.status, 'ok');
  assert.equal(catalog.releases[0].sha256, sha(bytes));
  assert.equal(catalog.releases[0].kind, 'msi');
  await fsp.rm(root, { recursive: true, force: true });
});

test('auto-discovery merges checked-in metadata notes and prefers the MSI as primary', async () => {
  const { root, releasesDir, websiteDir, config } = await fixture();
  const msi = 'FitnessAnalyzer-3.5.0-user.msi';
  const zip = 'FitnessAnalyzer-3.5.0-portable-win-x64.zip';
  await fsp.writeFile(path.join(releasesDir, msi), Buffer.from('msi bytes'));
  await fsp.writeFile(path.join(releasesDir, zip), Buffer.from('zip bytes'));
  await fsp.writeFile(path.join(websiteDir, 'releases.json'), JSON.stringify({
    releases: [{
      id: '3.5.0-portable', version: '3.5.0', kind: 'portable', fileName: zip,
      notes: ['Windows 便携版']
    }]
  }), 'utf8');
  clearReleaseCache();
  const catalog = await getReleases(config, { force: true });
  assert.equal(catalog.status, 'ok');
  const portable = catalog.releases.find((item) => item.fileName === zip);
  assert.ok(portable);
  assert.deepEqual(portable.notes, ['Windows 便携版']);
  assert.equal(catalog.latest.kind, 'msi', 'MSI should be the primary download when present');
  await fsp.rm(root, { recursive: true, force: true });
});

test('path traversal file names in a manifest are ignored', async () => {
  const { root, releasesDir, config } = await fixture();
  await writeManifest(releasesDir, [{ id: 'evil', version: '3.5.0', kind: 'msi', fileName: '../outside.msi' }]);
  clearReleaseCache();
  const catalog = await getReleases(config, { force: true });
  assert.equal(catalog.releases.length, 0);
  assert.equal(catalog.status, 'no_artifacts');
  await fsp.rm(root, { recursive: true, force: true });
});

test('formatReleaseSize and parseSha256Sums handle real inputs', async () => {
  assert.equal(formatReleaseSize(512), '512 B');
  assert.equal(formatReleaseSize(1536), '1.5 KB');
  assert.equal(formatReleaseSize(85_121_046), '81.2 MB');
  assert.equal(formatReleaseSize(null), '—');
  const sums = parseSha256Sums('A'.repeat(64) + '  file one.zip\n' + 'b'.repeat(64) + ' *file2.msi\ninvalid\n');
  assert.equal(sums.get('file one.zip'), 'a'.repeat(64));
  assert.equal(sums.get('file2.msi'), 'b'.repeat(64));
  assert.equal(sums.size, 2);
});

test('sha256File streams the digest of a real file', async () => {
  const dir = await fsp.mkdtemp(path.join(os.tmpdir(), 'fa-sha-'));
  const file = path.join(dir, 'a.bin');
  await fsp.writeFile(file, 'abc');
  assert.equal(await sha256File(file), sha('abc'));
  await fsp.rm(dir, { recursive: true, force: true });
});
