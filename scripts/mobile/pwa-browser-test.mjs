import { spawn } from 'node:child_process';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { setTimeout as sleep } from 'node:timers/promises';

const BASE = process.env.PWA_BASE;
const CODE = process.env.PWA_PAIR_CODE;
const CHROME = process.env.PWA_CHROME;
const PROFILE = process.env.PWA_PROFILE;
const OUT = process.env.PWA_OUT || 'target/pwa-browser-result.json';
const PORT = Number(process.env.PWA_CDP_PORT || '9333');
if (!BASE || !CODE || !CHROME) throw new Error('PWA_BASE/PWA_PAIR_CODE/PWA_CHROME required');
mkdirSync(PROFILE, { recursive: true });
mkdirSync(OUT.replace(/[/\\][^/\\]+$/, ''), { recursive: true });

const chrome = spawn(CHROME, [
  '--headless=new', '--disable-gpu', '--no-sandbox', '--no-first-run',
  '--no-default-browser-check', '--ignore-certificate-errors',
  '--remote-debugging-port=' + PORT, '--user-data-dir=' + PROFILE,
  '--window-size=390,844', 'about:blank'
], { stdio: 'ignore' });

let ws;
async function connect() {
  for (let i = 0; i < 60; i++) {
    try {
      const list = await fetch('http://127.0.0.1:' + PORT + '/json/list').then(r => r.json());
      const target = list.find(t => t.type === 'page');
      if (target) {
        ws = new WebSocket(target.webSocketDebuggerUrl);
        await new Promise((resolve, reject) => {
          ws.addEventListener('open', resolve, { once: true });
          ws.addEventListener('error', reject, { once: true });
        });
        return;
      }
    } catch (error) { /* retry */ }
    await sleep(250);
  }
  throw new Error('Chrome CDP not reachable');
}

let seq = 0;
const pending = new Map();
ws?.addEventListener('message', () => {});
function send(method, params = {}) {
  const id = ++seq;
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });
}
async function evaluate(expression) {
  const response = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
  if (response.exceptionDetails) throw new Error('EVAL: ' + JSON.stringify(response.exceptionDetails));
  return response.result ? response.result.value : undefined;
}
async function waitFor(expression, timeoutMs = 15000) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    try { if (await evaluate(expression)) return true; } catch (error) { /* retry */ }
    await sleep(200);
  }
  throw new Error('TIMEOUT: ' + expression);
}
async function navigate(url) {
  await send('Page.navigate', { url });
  await sleep(1200);
}

const steps = [];
function step(name, value) { steps.push({ name, value }); }

try {
  await connect();
  ws.addEventListener('message', (event) => {
    const message = JSON.parse(event.data);
    if (message.id && pending.has(message.id)) {
      const entry = pending.get(message.id); pending.delete(message.id);
      if (message.error) entry.reject(new Error(JSON.stringify(message.error)));
      else entry.resolve(message.result || {});
    }
  });
  await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
  await navigate(BASE + '/mobile/');
  await waitFor("document.getElementById('pair-screen') && !document.getElementById('pair-screen').hidden", 15000);
  step('pair_screen_loaded', true);
  await evaluate(`(() => { document.getElementById('pair-code').value = ${JSON.stringify(CODE)}; document.getElementById('device-name').value = 'Automated Phone'; document.getElementById('pair-button').click(); return true; })()`);
  await waitFor("!!localStorage.getItem('fa.api.token')", 15000);
  step('paired', true);
  await waitFor("document.getElementById('today-screen') && !document.getElementById('today-screen').hidden", 15000);
  await waitFor("!document.getElementById('start-workout').disabled", 15000);
  step('prescription_loaded', true);
  await evaluate("document.getElementById('start-workout').click(); true");
  await waitFor("document.getElementById('workout-screen') && !document.getElementById('workout-screen').hidden", 10000);
  step('workout_started', true);
  await evaluate("document.querySelectorAll('#exercise-list input[type=checkbox]')[0].click(); true");
  await sleep(600);
  step('first_set_checked', true);
  await navigate(BASE + '/mobile/');
  await waitFor("document.getElementById('resume-workout') && !document.getElementById('resume-workout').hidden", 15000);
  step('draft_recovered_after_reload', true);
  await evaluate("document.getElementById('resume-workout').click(); true");
  await waitFor("document.getElementById('workout-screen') && !document.getElementById('workout-screen').hidden", 10000);
  await evaluate("document.querySelectorAll('#exercise-list input[type=checkbox]').forEach(c => { if (!c.checked) c.click(); }); true");
  await evaluate("document.getElementById('finish-workout').click(); true");
  await waitFor("document.getElementById('progress-screen') && !document.getElementById('progress-screen').hidden", 15000);
  await waitFor("indexedDB.open('fitness-analyzer-mobile') && true", 5000);
  await sleep(2500);
  const localState = await evaluate(`new Promise((resolve) => { const r = indexedDB.open('fitness-analyzer-mobile'); r.onsuccess = () => { const db = r.result; const tx = db.transaction(['sessions','outbox'], 'readonly'); let sessions = null, outbox = null; tx.objectStore('sessions').count().onsuccess = e => { sessions = e.target.result; if (outbox !== null) resolve({ sessions, outbox }); }; tx.objectStore('outbox').count().onsuccess = e => { outbox = e.target.result; if (sessions !== null) resolve({ sessions, outbox }); }; }; }), true`);
  step('indexeddb_sessions', localState);
  const remote = await evaluate(`fetch('/api/v1/workouts?from=' + new Date(Date.now() - 86400000).toLocaleDateString('sv-SE') + '&to=' + new Date().toLocaleDateString('sv-SE'), { headers: { Authorization: 'Bearer ' + localStorage.getItem('fa.api.token') } }).then(r => r.json()).then(d => d.sessions ? d.sessions.length : -1)`, true);
  step('server_sessions', remote);
  const swReady = await evaluate("navigator.serviceWorker.ready.then(r => !!(r && r.active))", true).catch(() => false);
  step('service_worker_ready', swReady);
  await send('Network.emulateNetworkConditions', { offline: true, latency: 0, downloadThroughput: 0, uploadThroughput: 0 });
  await send('Page.reload'); await sleep(1500);
  const offlineShell = await evaluate("document.body && document.body.textContent.includes('Fitness Analyzer')", true);
  step('offline_shell', offlineShell);
  const offlineSessions = await evaluate(`new Promise((resolve) => { const r = indexedDB.open('fitness-analyzer-mobile'); r.onsuccess = () => { const tx = r.result.transaction('sessions','readonly'); tx.objectStore('sessions').count().onsuccess = e => resolve(e.target.result); }; })`, true);
  step('offline_sessions', offlineSessions);
  if (!offlineShell || offlineSessions < 1) throw new Error('offline persistence failed');
  // A4：离线完成一次训练后，状态必须显示待同步/离线，不能显示全部同步完成。
  const canStartOffline = await evaluate("!document.getElementById('start-workout').disabled", true);
  if (canStartOffline) {
    await evaluate("document.getElementById('start-workout').click(); true");
    await waitFor("document.getElementById('workout-screen') && !document.getElementById('workout-screen').hidden", 10000);
    await evaluate("document.querySelectorAll('#exercise-list input[type=checkbox]')[0].click(); true");
    await sleep(500);
    await evaluate("document.getElementById('finish-workout').click(); true");
    await waitFor("document.getElementById('progress-screen') && !document.getElementById('progress-screen').hidden", 15000);
    await sleep(800);
    const pendingStatus = await evaluate("document.getElementById('sync-status').textContent", true);
    const outboxCount = await evaluate(`new Promise((resolve) => { const r = indexedDB.open('fitness-analyzer-mobile'); r.onsuccess = () => { const tx = r.result.transaction('outbox','readonly'); tx.objectStore('outbox').count().onsuccess = e => resolve(e.target.result); }; })`, true);
    step('offline_pending_status', pendingStatus);
    step('offline_pending_outbox', outboxCount);
    if (outboxCount < 1 || /同步完成|Sync complete/.test(pendingStatus)) throw new Error('pending sync status is wrong: ' + pendingStatus);
    await send('Network.emulateNetworkConditions', { offline: false, latency: 0, downloadThroughput: -1, uploadThroughput: -1 });
    await evaluate("window.dispatchEvent(new Event('online')); true");
    await sleep(3500);
    step('online_state', await evaluate("({online: navigator.onLine, token: !!localStorage.getItem('fa.api.token'), status: document.getElementById('sync-status').textContent})", true));
    step('outbox_debug', await evaluate(`new Promise((resolve) => { const r = indexedDB.open('fitness-analyzer-mobile'); r.onsuccess = () => { const tx = r.result.transaction('outbox','readonly'); const req = tx.objectStore('outbox').getAll(); req.onsuccess = () => resolve(req.result.map(x => ({id:x.id, state:x.syncState, retry:x.nextRetryAt, err:x.lastError}))); }; })`, true));
    const afterState = await evaluate(`new Promise((resolve) => { const r = indexedDB.open('fitness-analyzer-mobile'); r.onsuccess = () => { const tx = r.result.transaction('outbox','readonly'); const req = tx.objectStore('outbox').getAll(); req.onsuccess = () => resolve(req.result.map(x => ({state:x.syncState, error:x.lastError}))); }; })`, true);
    step('online_outbox_after_retry', afterState);
    const afterStatus = await evaluate("document.getElementById('sync-status').textContent", true);
    if (afterState.length > 0 && !afterState.every(x => x.state === 'CONFLICT')) throw new Error('pending workout not resolved or conflict: ' + JSON.stringify(afterState));
    if (/同步完成|Sync complete/.test(afterStatus) && afterState.length > 0) throw new Error('reported complete with pending conflict');
  }
  writeFileSync(OUT, JSON.stringify({ ok: true, steps }, null, 2));
} catch (error) {
  writeFileSync(OUT, JSON.stringify({ ok: false, error: String(error), steps }, null, 2));
  process.exitCode = 1;
} finally {
  try { chrome.kill(); } catch (ignored) {}
}
