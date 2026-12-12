import net from 'node:net';
import fs from 'node:fs';
import path from 'node:path';

const env = (n, d) => (process.env[n] && process.env[n].length ? process.env[n] : d);
const CLOUD = env('FA_OUTAGE_CLOUD_BASE', 'http://127.0.0.1:8082');
const KC = env('FA_OIDC_ISSUER_URI', 'http://127.0.0.1:8180/realms/fitnessanalyzer');
const PROXY_PORT = Number(env('FA_OUTAGE_PROXY_PORT', '8544'));
const KC_HOST = env('FA_OUTAGE_KC_HOST', '127.0.0.1');
const KC_PORT = Number(env('FA_OUTAGE_KC_PORT', '8180'));
const USER = env('FA_TEST_USER_B', 'fa.test.b@fitnessanalyzer.example');
const PASSWORD = env('FA_TEST_PASSWORD_B', 'FaTestB!2345');
const CLIENT = env('FA_TEST_CLIENT_ID', 'fitnessanalyzer-desktop');
const OUT = env('FA_OUTAGE_EVIDENCE', 'docs/evidence/3.4-qual/B/revocation-outage.json');
const started = new Date().toISOString();
const evidence = { kind: 'revocation-outage', startedAt: started, cloud: CLOUD, issuer: KC, proxyPort: PROXY_PORT, steps: [], ok: false };
const step = (name, detail) => { evidence.steps.push({ at: new Date().toISOString(), name, ...detail }); console.log('[OUTAGE] ' + name + ' ' + JSON.stringify(detail)); };

let proxy = null;
const sockets = new Set();
function startProxy() {
  return new Promise((resolve, reject) => {
    proxy = net.createServer((client) => {
      const upstream = net.connect(KC_PORT, KC_HOST);
      sockets.add(client); sockets.add(upstream);
      client.pipe(upstream); upstream.pipe(client);
      const close = () => { try { client.destroy(); } catch {} try { upstream.destroy(); } catch {} sockets.delete(client); sockets.delete(upstream); };
      client.on('error', close); upstream.on('error', close); client.on('close', close); upstream.on('close', close);
    });
    proxy.on('error', reject);
    proxy.listen(PROXY_PORT, '127.0.0.1', () => resolve());
  });
}
function stopProxy() {
  return new Promise((resolve) => {
    for (const s of sockets) { try { s.destroy(); } catch {} }
    sockets.clear();
    if (!proxy) return resolve();
    proxy.close(() => { proxy = null; resolve(); });
  });
}

async function form(url, values) {
  const body = new URLSearchParams(values).toString();
  const r = await fetch(url, { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' }, body });
  const text = await r.text();
  let json = null; try { json = JSON.parse(text); } catch {}
  return { status: r.status, json, text };
}
async function login() {
  const r = await form(KC + '/protocol/openid-connect/token', { grant_type: 'password', client_id: CLIENT, username: USER, password: PASSWORD, scope: 'openid profile email' });
  if (r.status !== 200) throw new Error('token endpoint ' + r.status + ': ' + r.text.slice(0, 200));
  const payload = JSON.parse(Buffer.from(r.json.access_token.split('.')[1], 'base64url').toString('utf8'));
  return { access: r.json.access_token, refresh: r.json.refresh_token, sid: payload.sid };
}
async function api(method, p, token, deviceKey, body) {
  const headers = { Accept: 'application/json' };
  if (token) headers.Authorization = 'Bearer ' + token;
  if (deviceKey) headers['X-Device-Key'] = deviceKey;
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const r = await fetch(CLOUD + p, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const text = await r.text();
  let json = null; try { json = JSON.parse(text); } catch {}
  return { status: r.status, json, text };
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

try {
  await startProxy();
  step('proxy-up', { port: PROXY_PORT, target: KC_HOST + ':' + KC_PORT });
  const b1 = await login();
  const b2 = await login();
  step('login', { distinctSids: b1.sid !== b2.sid });
  const ws = await api('POST', '/v1/workspaces', b1.access, null, { clientWorkspaceId: 'outage-' + crypto.randomUUID(), displayName: 'Revocation outage rehearsal', schemaVersion: 20 });
  if (ws.status !== 201) throw new Error('workspace create ' + ws.status + ': ' + ws.text);
  const workspaceId = ws.json.id;
  const key1 = crypto.randomUUID(); const key2 = crypto.randomUUID();
  const d1 = await api('POST', '/v1/workspaces/' + workspaceId + '/devices', b1.access, null, { deviceKey: key1, name: 'outage-target', platform: 'WINDOWS' });
  const d2 = await api('POST', '/v1/workspaces/' + workspaceId + '/devices', b2.access, null, { deviceKey: key2, name: 'outage-witness', platform: 'WINDOWS' });
  if (d1.status !== 201 || d2.status !== 201) throw new Error('device register ' + d1.status + '/' + d2.status + ': ' + d1.text + ' ' + d2.text);
  const deviceId = d1.json.deviceId;
  const before = await api('GET', '/v1/workspaces/' + workspaceId, b1.access, key1);
  step('baseline-access', { status: before.status, deviceId });
  if (before.status !== 200) throw new Error('baseline access ' + before.status);

  await stopProxy();
  evidence.outageStartedAt = new Date().toISOString();
  step('proxy-down', { port: PROXY_PORT });
  await sleep(600);
  const revoke = await api('DELETE', '/v1/workspaces/' + workspaceId + '/devices/' + deviceId, b2.access, null);
  step('revoke-while-idp-down', { status: revoke.status, code: revoke.json && revoke.json.code });
  const denied1 = await api('GET', '/v1/workspaces/' + workspaceId, b1.access, key1);
  const denied2 = await api('GET', '/v1/accounts/me', b1.access, null);
  const witness = await api('GET', '/v1/workspaces/' + workspaceId, b2.access, key2);
  step('denial-during-outage', { targetWorkspace: denied1.status, targetAccount: denied2.status, otherDevice: witness.status });
  if (revoke.status !== 503 || (revoke.json && revoke.json.code) !== 'device_revoke_failed') throw new Error('expected 503 device_revoke_failed, got ' + revoke.status + ' ' + revoke.text);
  if (denied1.status !== 403 || denied2.status !== 403) throw new Error('access not denied during outage: ' + denied1.status + '/' + denied2.status);
  if (witness.status !== 200) throw new Error('other device was affected: ' + witness.status);
  const retry = await api('DELETE', '/v1/workspaces/' + workspaceId + '/devices/' + deviceId, b2.access, null);
  step('retry-while-down', { status: retry.status });
  if (retry.status !== 503) throw new Error('retry must still be 503, got ' + retry.status);

  await startProxy();
  evidence.recoveryStartedAt = new Date().toISOString();
  step('proxy-restored', { port: PROXY_PORT });
  let converged = null;
  const deadline = Date.now() + 150000;
  while (Date.now() < deadline) {
    await sleep(3000);
    const list = await api('GET', '/v1/workspaces/' + workspaceId + '/devices', b2.access, key2);
    if (list.status !== 200) { step('poll-devices', { status: list.status }); continue; }
    const target = (list.json || []).find((d) => d.deviceId === deviceId || d.id === deviceId);
    if (target && target.state === 'REVOKED') { converged = target; break; }
  }
  const convergenceMs = Date.now() - Date.parse(evidence.recoveryStartedAt);
  step('convergence', { converged: !!converged, withinMs: convergenceMs, state: converged && converged.state });
  if (!converged) throw new Error('revocation did not converge within 150s');
  const afterTarget = await api('GET', '/v1/workspaces/' + workspaceId, b1.access, key1);
  const afterWitness = await api('GET', '/v1/workspaces/' + workspaceId, b2.access, key2);
  const refresh1 = await form(KC + '/protocol/openid-connect/token', { grant_type: 'refresh_token', client_id: CLIENT, refresh_token: b1.refresh });
  const refresh2 = await form(KC + '/protocol/openid-connect/token', { grant_type: 'refresh_token', client_id: CLIENT, refresh_token: b2.refresh });
  step('post-convergence', { targetAccess: afterTarget.status, witnessAccess: afterWitness.status, targetRefresh: refresh1.status, targetRefreshError: refresh1.json && refresh1.json.error, witnessRefresh: refresh2.status });
  if (afterTarget.status !== 403) throw new Error('target still authorized after convergence: ' + afterTarget.status);
  if (afterWitness.status !== 200) throw new Error('witness lost access: ' + afterWitness.status);
  if (refresh1.status !== 400 || (refresh1.json && refresh1.json.error) !== 'invalid_grant') throw new Error('IdP session not terminated: ' + refresh1.status + ' ' + refresh1.text.slice(0, 200));
  if (refresh2.status !== 200) throw new Error('witness refresh failed: ' + refresh2.status);
  evidence.ok = true;
  evidence.finishedAt = new Date().toISOString();
} catch (e) {
  evidence.error = String(e && e.stack || e);
  console.error('[OUTAGE][FAIL] ' + evidence.error);
} finally {
  try { await stopProxy(); } catch {}
  const target = path.resolve(OUT);
  fs.mkdirSync(path.dirname(target), { recursive: true });
  fs.writeFileSync(target, JSON.stringify(evidence, null, 2));
  console.log('OUTAGE_EVIDENCE=' + target + ' ok=' + evidence.ok);
  process.exit(evidence.ok ? 0 : 1);
}
