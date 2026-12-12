/* FitnessAnalyzer 3.5-B Lite：云模式真实浏览器测试（零依赖：Node 静态 Mock BFF + Chrome CDP）。
 * 验证：/app/ 云模式入口、恢复凭据解锁、日程缓存、离线新增 Outbox、在线 push/ack、日程冲突提示、
 * 退出云模式、/mobile/ 局域网模式未破坏。
 * 运行：node scripts/mobile/cloud-browser-test.mjs（需要本机 Chrome；PWA_CHROME 可覆盖路径）
 * 结果写入 target/cloud-browser-result.json（gitignore）；不作为生产证据，只证明本地真机浏览器行为。 */
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { setTimeout as sleep } from 'node:timers/promises';
import { startMockSyncBff, localDateText } from './mock-sync-bff.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const projectRoot = path.resolve(here, '../..');
const OUT = process.env.PWA_CLOUD_OUT || path.join(projectRoot, 'target/cloud-browser-result.json');
const PROFILE = process.env.PWA_CLOUD_PROFILE || path.join(projectRoot, 'target/cloud-browser-profile');
const PORT = Number(process.env.PWA_CLOUD_CDP_PORT || '9345');
const CHROME_CANDIDATES = [
  process.env.PWA_CHROME,
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
  '/usr/bin/google-chrome', '/usr/bin/chromium', '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'
].filter(Boolean);
const CHROME = CHROME_CANDIDATES.find((candidate) => existsSync(candidate));
if (!CHROME) { console.error('未找到 Chrome/Edge；可用 PWA_CHROME 指定路径'); process.exit(2); }
mkdirSync(path.dirname(OUT), { recursive: true });
rmSync(PROFILE, { recursive: true, force: true });
mkdirSync(PROFILE, { recursive: true });

// 页面内 IndexedDB 快照（一次读取 meta/sessions/outbox/schedules/conflicts）
const P_STATE = '(function(){return new Promise(function(resolve){var r=indexedDB.open("fitness-analyzer-mobile",2);r.onerror=function(){resolve({error:String(r.error)})};r.onsuccess=function(){var db=r.result;var tx=db.transaction(["meta","sessions","outbox","schedules","conflicts"],"readonly");var out={};tx.objectStore("meta").get("syncKey").onsuccess=function(e){out.syncKey=e.target.result?e.target.result.value:null};tx.objectStore("meta").get("cursor").onsuccess=function(e){out.cursor=e.target.result?e.target.result.value:null};tx.objectStore("sessions").getAll().onsuccess=function(e){out.sessions=(e.target.result||[]).map(function(x){return {id:x.id,syncState:x.syncState,synced:!!x.synced,title:x.title||x.planName}})};tx.objectStore("outbox").getAll().onsuccess=function(e){out.outbox=(e.target.result||[]).map(function(x){return {id:x.id,receiptId:x.receiptId,state:x.state,entityType:x.entityType,payloadOpaque:String(x.payload||"").indexOf("FA-SYNC-SESSION/1")<0,payloadLen:String(x.payload||"").length,lastError:x.lastError}})};tx.objectStore("schedules").getAll().onsuccess=function(e){out.schedules=(e.target.result||[]).map(function(x){return {workoutId:x.workoutId,revision:x.revision,name:(x.schedule&&(x.schedule.name||x.schedule.planName))||null}})};tx.objectStore("conflicts").getAll().onsuccess=function(e){out.conflicts=(e.target.result||[]).map(function(x){return {id:x.id,kind:x.kind,entityId:x.entityId}})};tx.oncomplete=function(){resolve(out)};};})})()';

const steps = [];
const diagnostics = [];
function step(name, value) { steps.push({ name, value }); }
function note(kind, detail) { diagnostics.push({ kind, detail: String(detail).slice(0, 2000), at: Date.now() }); }

const chrome = spawn(CHROME, [
  '--headless=new', '--disable-gpu', '--no-sandbox', '--no-first-run', '--no-default-browser-check',
  '--disable-background-networking', '--remote-debugging-port=' + PORT, '--user-data-dir=' + PROFILE,
  '--window-size=390,844', 'about:blank'
], { stdio: 'ignore' });

let ws = null; let seq = 0; const pending = new Map();
async function connect() {
  for (let attempt = 0; attempt < 100; attempt += 1) {
    try {
      const list = await fetch('http://127.0.0.1:' + PORT + '/json/list').then((response) => response.json());
      const target = list.find((entry) => entry.type === 'page');
      if (target) {
        ws = new WebSocket(target.webSocketDebuggerUrl);
        await new Promise((resolve, reject) => {
          ws.addEventListener('open', resolve, { once: true });
          ws.addEventListener('error', reject, { once: true });
        });
        ws.addEventListener('message', (event) => {
          const message = JSON.parse(event.data);
          if (!message.id) {
            if (message.method === 'Runtime.exceptionThrown') note('exception', JSON.stringify(message.params && message.params.exceptionDetails));
            if (message.method === 'Runtime.consoleAPICalled') note('console', (message.params.type || '') + ': ' + (message.params.args || []).map((arg) => arg.value !== undefined ? arg.value : (arg.description || '')).join(' '));
            if (message.method === 'Log.entryAdded') note('log', (message.params.entry && message.params.entry.text) || '');
          }
          if (message.id && pending.has(message.id)) {
            const entry = pending.get(message.id); pending.delete(message.id);
            if (message.error) entry.reject(new Error(JSON.stringify(message.error)));
            else entry.resolve(message.result || {});
          }
        });
        return;
      }
    } catch (error) { /* retry */ }
    await sleep(250);
  }
  throw new Error('Chrome CDP 不可达');
}
function send(method, params = {}) {
  const id = ++seq;
  return new Promise((resolve, reject) => { pending.set(id, { resolve, reject }); ws.send(JSON.stringify({ id, method, params })); });
}
async function evaluate(expression) {
  const response = await send('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
  if (response.exceptionDetails) throw new Error('EVAL: ' + JSON.stringify(response.exceptionDetails));
  return response.result ? response.result.value : undefined;
}
async function waitFor(expression, timeoutMs = 20000, label = '') {
  const started = Date.now(); let lastError = null;
  while (Date.now() - started < timeoutMs) {
    try { if (await evaluate(expression)) return true; } catch (error) { lastError = error; }
    await sleep(200);
  }
  throw new Error('TIMEOUT' + (label ? ' ' + label : '') + ': ' + expression + (lastError ? ' (' + lastError.message + ')' : ''));
}
async function waitState(predicate, timeoutMs = 25000, label = '') {
  const started = Date.now(); let last = null;
  while (Date.now() - started < timeoutMs) {
    try { last = await evaluate(P_STATE); if (predicate(last)) return last; } catch (error) { last = { error: error.message }; }
    await sleep(250);
  }
  throw new Error('TIMEOUT_STATE' + (label ? ' ' + label : '') + ': ' + JSON.stringify(last));
}
async function navigate(url) { await send('Page.navigate', { url }); await sleep(1200); }

let bff = null;
try {
  bff = await startMockSyncBff();
  await bff.seedKeyEnvelope();
  await bff.seedSchedule({ scheduledDate: localDateText(), name: 'Push A' });
  await connect();
  await send('Page.enable'); await send('Runtime.enable'); await send('Network.enable');
  await send('Page.setDownloadBehavior', { behavior: 'deny' }).catch(() => {});
  // 1) /app/ 云模式入口
  await navigate(bff.url + '/app/');
  await waitFor('document.getElementById("cloud-unlock-screen") && !document.getElementById("cloud-unlock-screen").hidden', 25000, 'unlock screen');
  step('cloud_mode_detected', await evaluate('({ path: location.pathname, pairHidden: document.getElementById("pair-screen").hidden, unlockVisible: !document.getElementById("cloud-unlock-screen").hidden, workspaceText: document.getElementById("cloud-unlock-workspace").textContent })'));
  // 2) 恢复凭据解锁
  await evaluate('(function(){ document.getElementById("cloud-credential").value = ' + JSON.stringify(bff.credentialDisplay) + '; document.getElementById("cloud-unlock").click(); return true; })()');
  await waitFor('document.getElementById("today-screen") && !document.getElementById("today-screen").hidden && !document.getElementById("start-workout").disabled', 30000, 'today screen after unlock');
  const unlockedState = await waitState((state) => state && state.syncKey && state.cursor && state.schedules.length === 1 && state.schedules[0].name === 'Push A');
  step('unlocked_and_schedule_cached', { schedule: unlockedState.schedules, cursor: unlockedState.cursor.seq, keyVersion: unlockedState.syncKey.keyVersion, todayText: await evaluate('document.getElementById("today-cards").textContent') });
  // 3) 离线新增
  const offlineApplied = await evaluate('(function(){ try { Object.defineProperty(navigator,"onLine",{get:function(){return false},configurable:true}); } catch(e) { return false; } window.dispatchEvent(new Event("offline")); return navigator.onLine === false; })()');
  if (!offlineApplied) await send('Network.emulateNetworkConditions', { offline: true, latency: 0, downloadThroughput: 0, uploadThroughput: 0 });
  step('offline_simulated', offlineApplied ? 'navigator.onLine override' : 'CDP Network.emulateNetworkConditions');
  await evaluate('document.getElementById("start-workout").click(); true');
  await waitFor('document.getElementById("workout-screen") && !document.getElementById("workout-screen").hidden', 10000, 'workout screen');
  await evaluate('document.querySelectorAll("#exercise-list input[type=checkbox]")[0].click(); true');
  await sleep(600);
  await evaluate('document.getElementById("finish-workout").click(); true');
  await waitFor('document.getElementById("progress-screen") && !document.getElementById("progress-screen").hidden', 15000, 'progress screen');
  const offlineState = await waitState((state) => state && state.sessions.length === 1 && state.outbox.length === 1);
  step('offline_outbox', { sessions: offlineState.sessions, outbox: offlineState.outbox, statusText: await evaluate('document.getElementById("sync-status").textContent') });
  const outboxRow = offlineState.outbox[0];
  if (!outboxRow.receiptId || !/^[0-9a-f-]{36}$/.test(outboxRow.receiptId) || !outboxRow.payloadOpaque || outboxRow.state === 'SYNCED') throw new Error('离线 Outbox 不符合契约: ' + JSON.stringify(outboxRow));
  if (bff.state.records.length !== 2) throw new Error('离线时不应有 push 记录: ' + bff.state.records.length);
  // 4) 网络恢复 -> push/pull/ack
  await evaluate('(function(){ try { Object.defineProperty(navigator,"onLine",{get:function(){return true},configurable:true}); } catch(e) {} window.dispatchEvent(new Event("online")); return true; })()');
  await send('Network.emulateNetworkConditions', { offline: false, latency: 0, downloadThroughput: -1, uploadThroughput: -1 }).catch(() => {});
  const syncedState = await waitState((state) => state && state.outbox.length === 1 && state.outbox[0].state === 'SYNCED' && state.sessions[0] && state.sessions[0].synced === true, 30000);
  step('online_push_pull_ack', { outbox: syncedState.outbox, serverRecords: bff.state.records.length, serverAck: bff.state.device.lastAckSeq, statusText: await evaluate('document.getElementById("sync-status").textContent') });
  if (bff.state.records.length !== 3) throw new Error('服务端应收到 1 条 SESSION 记录，实际 ' + bff.state.records.length);
  const pushed = bff.state.records.find((row) => row.entityType === 'SESSION');
  if (!pushed || pushed.payload.indexOf('FA-SYNC-SESSION/1') >= 0) throw new Error('服务端记录不是密文');
  // 5) 日程冲突提示（桌面是权威，PWA 不静默覆盖）
  await bff.seedSchedule({ scheduledDate: localDateText(), revision: 3, name: 'Push A (edited)' });
  await evaluate('document.getElementById("sync-now").click(); true');
  await waitFor('document.querySelectorAll("#conflict-list .conflict").length > 0', 25000, 'conflict hint');
  const conflictState = await waitState((state) => state && state.conflicts.length >= 1);
  step('schedule_conflict_visible', { conflicts: conflictState.conflicts, localSchedule: conflictState.schedules, conflictText: await evaluate('document.getElementById("conflict-list").textContent') });
  if (conflictState.schedules[0].name !== 'Push A') throw new Error('冲突时不得静默覆盖本地缓存: ' + JSON.stringify(conflictState.schedules));
  await evaluate('document.querySelectorAll("#conflict-list button")[0].click(); true');
  const adopted = await waitState((state) => state && state.conflicts.length === 0 && state.schedules[0].name === 'Push A (edited)');
  step('conflict_adopted', { schedules: adopted.schedules, conflicts: adopted.conflicts });
  // 5b) Service Worker shell 缓存 v3：缓存模块、不缓存 API
  const swInfo = await evaluate('navigator.serviceWorker.ready.then(function(registration){ return caches.keys().then(function(keys){ return caches.open("fa-mobile-shell-v3").then(function(cache){ return Promise.all([cache.match("/app/cloud-app.mjs"), cache.match("/app/sync-core.mjs"), cache.match("/api/session")]).then(function(matches){ return { ready: !!(registration && registration.active), caches: keys, cloudAppCached: !!matches[0], syncCoreCached: !!matches[1], apiCached: !!matches[2] }; }); }); }); })');
  step('service_worker_shell_cache', swInfo);
  if (!swInfo.ready || !swInfo.cloudAppCached || !swInfo.syncCoreCached || swInfo.apiCached) throw new Error('SW shell 缓存不符合契约: ' + JSON.stringify(swInfo));
  // 6) 退出云模式 -> 登录屏
  await evaluate('document.getElementById("cloud-logout").click(); true');
  await waitFor('document.getElementById("cloud-login-screen") && !document.getElementById("cloud-login-screen").hidden', 25000, 'login screen after logout');
  step('cloud_logout', { session: bff.state.session, loginVisible: true });
  // 7) 局域网模式未破坏
  await navigate(bff.url + '/mobile/');
  await waitFor('document.getElementById("pair-screen") && !document.getElementById("pair-screen").hidden', 20000, 'LAN pair screen');
  step('lan_mode_intact', await evaluate('({ pairVisible: !document.getElementById("pair-screen").hidden, cloudLoginHidden: document.getElementById("cloud-login-screen").hidden, pairButton: !!document.getElementById("pair-button"), note: document.getElementById("today-note").textContent })'));
  writeFileSync(OUT, JSON.stringify({ ok: true, chrome: CHROME, mockBff: bff.url, steps }, null, 2));
  console.log('PASS cloud-browser-test: ' + steps.length + ' steps; ' + OUT);
} catch (error) {
  let snapshot = null;
  try {
    snapshot = await evaluate('(async function(){ var out = { url: location.href, title: document.title, screens: Array.from(document.querySelectorAll(".screen")).map(function(s){return {id:s.id,hidden:s.hidden}}), body: document.body ? document.body.textContent.slice(0, 800) : null }; try { var a = await fetch("/api/session"); out.sessionStatus = a.status; } catch (e) { out.sessionError = String(e); } try { var b = await fetch("/api/sync/workspaces"); out.workspacesStatus = b.status; out.workspacesBody = (await b.text()).slice(0,300); } catch (e) { out.workspacesError = String(e); } return out; })()');
  } catch (ignored) { /* diagnostics best effort */ }
  writeFileSync(OUT, JSON.stringify({ ok: false, error: String(error && error.stack || error), steps, diagnostics, snapshot, requests: bff ? bff.state.requests.slice(-30) : null }, null, 2));
  console.error('FAIL cloud-browser-test: ' + (error && error.message || error));
  process.exitCode = 1;
} finally {
  try { chrome.kill(); } catch (ignored) { /* ignore */ }
  if (bff) { try { await bff.close(); } catch (ignored) { /* ignore */ } }
}
