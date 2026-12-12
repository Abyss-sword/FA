import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { loadConfig, parseEnvFile, ConfigError } from '../lib/config.mjs';

test('parseEnvFile handles BOM, comments, quotes and blank values', () => {
  const values = parseEnvFile('\uFEFF# comment\nFA_WEB_PORT=8099\nFA_WEB_OIDC_CLIENT_SECRET="abc=def"\nEMPTY=\nNOT VALID=1\n');
  assert.equal(values.FA_WEB_PORT, '8099');
  assert.equal(values.FA_WEB_OIDC_CLIENT_SECRET, 'abc=def');
  assert.equal(values.EMPTY, '');
  assert.equal(values['NOT VALID'], undefined);
});

test('loadConfig gives local defaults and reads the .local-cloud env file', () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'fa-web-config-'));
  fs.mkdirSync(path.join(root, '.local-cloud'), { recursive: true });
  fs.writeFileSync(path.join(root, '.local-cloud', 'website-server.env'),
    'FA_WEB_PORT=8095\nFA_WEB_OIDC_CLIENT_SECRET=file-secret\nFA_WEB_COOKIE_SECURE=1\n', 'utf8');
  const config = loadConfig({ repoRoot: root, env: {} });
  assert.equal(config.port, 8095);
  assert.equal(config.clientId, 'fitnessanalyzer-web');
  assert.equal(config.clientSecret, 'file-secret');
  assert.equal(config.hasClientSecret, true);
  assert.equal(config.cookieSecure, true);
  assert.equal(config.bind, '127.0.0.1');
  assert.equal(config.origin, 'http://127.0.0.1:8095');
  fs.rmSync(root, { recursive: true, force: true });
});

test('process environment overrides the env file', () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'fa-web-config-'));
  fs.mkdirSync(path.join(root, '.local-cloud'), { recursive: true });
  fs.writeFileSync(path.join(root, '.local-cloud', 'website-server.env'), 'FA_WEB_PORT=8095\n', 'utf8');
  const config = loadConfig({ repoRoot: root, env: { FA_WEB_PORT: '8096', FA_WEB_OIDC_CLIENT_SECRET: 'env-secret' } });
  assert.equal(config.port, 8096);
  assert.equal(config.clientSecret, 'env-secret');
  fs.rmSync(root, { recursive: true, force: true });
});

test('loadConfig rejects non-loopback bind and invalid ports', () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'fa-web-config-'));
  assert.throws(() => loadConfig({ repoRoot: root, env: { FA_WEB_BIND: '0.0.0.0' } }), ConfigError);
  assert.throws(() => loadConfig({ repoRoot: root, env: { FA_WEB_PORT: 'not-a-port' } }), ConfigError);
  assert.throws(() => loadConfig({ repoRoot: root, env: { FA_WEB_PORT: '70000' } }), ConfigError);
  fs.rmSync(root, { recursive: true, force: true });
});
