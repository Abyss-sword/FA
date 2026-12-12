/* FitnessAnalyzer 3.5-B Lite：PWA 云模式（/app/）。
 * 账号经官网 BFF（/api/session、/api/sync/workspaces）；首次输入恢复凭据解锁 KEY_ENVELOPE；
 * 日程只读缓存；训练离线写 IndexedDB 事务 outbox + receiptId；push/pull/ack；网络恢复/可见性/30s 触发。
 * 本模块只在云模式动态加载（app.js 检测 /app/），局域网 /mobile/ 模式不加载 .mjs，保持原行为。 */
import * as core from './sync-core.mjs';
import * as model from './cloud-model.mjs';
import * as store from './sync-store.mjs';
import { createSyncEngine, createBffTransport, SyncHttpError } from './sync-engine.mjs';

const META = store.META;
const I18N = {
  zh: {
    'cloud.login.title': '云同步',
    'cloud.login.hint': '登录官网账号后即可在电脑关机时继续训练，电脑联网后自动获取并分析。',
    'cloud.login.action': '登录官网账号',
    'cloud.login.refresh': '刷新登录状态',
    'cloud.login.checking': '正在检查登录状态…',
    'cloud.login.offline': '当前离线，且本机还没有已解锁的云同步。联网后再试。',
    'cloud.login.failed': '无法连接官网服务，请稍后重试。',
    'cloud.workspace.title': '选择工作区',
    'cloud.workspace.hint': '选择一个已启用云同步的工作区。',
    'cloud.workspace.none': '账号下没有可用的工作区，请先在电脑上启用云同步。',
    'cloud.workspace.error': '读取工作区失败。',
    'cloud.workspace.back': '切换账号',
    'cloud.unlock.title': '解锁云同步',
    'cloud.unlock.hint': '输入电脑端「云同步」生成的恢复凭据（7 组 × 4 字符，可忽略 - 与空格）。',
    'cloud.unlock.credential': '恢复凭据',
    'cloud.unlock.action': '解锁并同步',
    'cloud.unlock.working': '正在校验凭据并同步…',
    'cloud.unlock.wrong': '恢复凭据不正确，或密钥信封已损坏。',
    'cloud.unlock.noenvelope': '电脑端还没有发布云同步密钥：请先在电脑端启用云同步并输入恢复凭据发布密钥。',
    'cloud.unlock.network': '网络不可用，无法读取密钥信封。已解锁后仍可离线记录。',
    'cloud.unlock.back': '返回工作区',
    'cloud.unlock.key': '密钥版本 {0}',
    'cloud.unlock.expired': '同步密钥已轮换，请重新输入恢复凭据。',
    'cloud.sync.idle': '尚未同步',
    'cloud.sync.syncing': '同步中…',
    'cloud.sync.done': '同步完成',
    'cloud.sync.offline': '离线，联网后自动重试',
    'cloud.sync.pending': '待同步 {0}',
    'cloud.sync.failed': '同步失败 {0}',
    'cloud.sync.conflict': '同步冲突 {0}',
    'cloud.sync.disabled': '同步功能未开放（服务端 FA_SYNC_ENABLED=false）',
    'cloud.sync.auth': '登录已过期，请重新登录。',
    'cloud.sync.error': '同步失败：{0}',
    'cloud.today.source': '日程来自电脑端（只读缓存）',
    'cloud.today.offline': '离线：使用缓存的电脑端日程',
    'cloud.today.sets': '{0} 组 · rev {1}',
    'cloud.today.choose': '今天有多条日程，请选择要开始的一条。',
    'cloud.today.none': '今天没有电脑端发布的训练日程；电脑联网发布后会出现在这里。',
    'cloud.workout.local': '本机保存，联网后自动上传；冲突不会覆盖电脑端记录。',
    'cloud.progress.local': '本机训练',
    'cloud.progress.pending': '待上传',
    'cloud.progress.synced': '已上传',
    'cloud.progress.conflict': '冲突提示',
    'cloud.progress.empty': '暂无线下训练记录',
    'cloud.panel.workspace': '云工作区',
    'cloud.panel.key': '密钥版本 {0} · 游标 {1}',
    'cloud.panel.lastSync': '最近同步 {0}',
    'cloud.panel.relock': '重新解锁',
    'cloud.panel.logout': '退出云模式',
    'cloud.panel.keeplocal': '保留本机记录',
    'cloud.panel.retry': '立即上传',
    'cloud.conflict.schedule': '日程冲突：{0} rev {1}',
    'cloud.conflict.outbox': '上传冲突：{0}',
    'cloud.conflict.adopt': '采用电脑端',
    'cloud.conflict.dismiss': '忽略提示',
    'cloud.conflict.adopted': '已采用电脑端日程。',
    'cloud.conflict.kept': '已保留本机记录。',
    'cloud.logout.confirm': '退出云模式？本机保留 {0} 条未同步训练，下次登录并解锁后会继续上传。',
    'cloud.logout.done': '已退出云模式。',
    'cloud.net.online': 'online',
    'cloud.net.offline': 'offline',
    'cloud.net.cloud': 'cloud',
    'workout.new.confirm': '已有未完成训练，开始新训练会放弃旧草稿。继续？',
    'workout.no.sets': '至少完成一组才能结束。',
    'workout.saved': '训练已保存在本机。',
    'workout.empty': '没有进行中的训练。',
    'workout.discard.confirm': '放弃当前草稿？',
    'today.resume': '继续未完成训练'
  },
  en: {
    'cloud.login.title': 'Cloud sync',
    'cloud.login.hint': 'Sign in to keep training while your PC is off; the desktop imports sessions when it is back online.',
    'cloud.login.action': 'Sign in',
    'cloud.login.refresh': 'Refresh sign-in',
    'cloud.login.checking': 'Checking sign-in…',
    'cloud.login.offline': 'Offline and no unlocked cloud sync on this device. Try again when online.',
    'cloud.login.failed': 'Cannot reach the website service. Try again later.',
    'cloud.workspace.title': 'Choose workspace',
    'cloud.workspace.hint': 'Choose a workspace with cloud sync enabled.',
    'cloud.workspace.none': 'No workspace available. Enable cloud sync on the desktop first.',
    'cloud.workspace.error': 'Failed to load workspaces.',
    'cloud.workspace.back': 'Switch account',
    'cloud.unlock.title': 'Unlock cloud sync',
    'cloud.unlock.hint': 'Enter the recovery credential generated on the desktop (7 groups of 4). Spaces and dashes are ignored.',
    'cloud.unlock.credential': 'Recovery credential',
    'cloud.unlock.action': 'Unlock and sync',
    'cloud.unlock.working': 'Verifying credential and syncing…',
    'cloud.unlock.wrong': 'Wrong recovery credential, or the key envelope is damaged.',
    'cloud.unlock.noenvelope': 'The desktop has not published a sync key yet. Enable cloud sync there first.',
    'cloud.unlock.network': 'Network unavailable; cannot read the key envelope. Unlocked data keeps working offline.',
    'cloud.unlock.back': 'Back to workspaces',
    'cloud.unlock.key': 'Key version {0}',
    'cloud.unlock.expired': 'Sync key rotated. Re-enter the recovery credential.',
    'cloud.sync.idle': 'Not synced yet',
    'cloud.sync.syncing': 'Syncing…',
    'cloud.sync.done': 'Sync complete',
    'cloud.sync.offline': 'Offline; will retry',
    'cloud.sync.pending': 'Pending {0}',
    'cloud.sync.failed': 'Sync failed {0}',
    'cloud.sync.conflict': 'Conflicts {0}',
    'cloud.sync.disabled': 'Sync is not enabled (server FA_SYNC_ENABLED=false)',
    'cloud.sync.auth': 'Session expired. Sign in again.',
    'cloud.sync.error': 'Sync failed: {0}',
    'cloud.today.source': 'Schedule from desktop (read-only cache)',
    'cloud.today.offline': 'Offline: cached desktop schedule',
    'cloud.today.sets': '{0} sets · rev {1}',
    'cloud.today.choose': 'Multiple schedules today. Choose one to start.',
    'cloud.today.none': 'No schedule published for today. It appears here after the desktop publishes one.',
    'cloud.workout.local': 'Saved locally; uploads when online. Conflicts never overwrite desktop records.',
    'cloud.progress.local': 'Local sessions',
    'cloud.progress.pending': 'Pending upload',
    'cloud.progress.synced': 'Uploaded',
    'cloud.progress.conflict': 'Conflict hints',
    'cloud.progress.empty': 'No offline sessions yet',
    'cloud.panel.workspace': 'Cloud workspace',
    'cloud.panel.key': 'Key v{0} · cursor {1}',
    'cloud.panel.lastSync': 'Last sync {0}',
    'cloud.panel.relock': 'Re-unlock',
    'cloud.panel.logout': 'Exit cloud mode',
    'cloud.panel.keeplocal': 'Keep local record',
    'cloud.panel.retry': 'Upload now',
    'cloud.conflict.schedule': 'Schedule conflict: {0} rev {1}',
    'cloud.conflict.outbox': 'Upload conflict: {0}',
    'cloud.conflict.adopt': 'Use desktop version',
    'cloud.conflict.dismiss': 'Dismiss',
    'cloud.conflict.adopted': 'Desktop schedule adopted.',
    'cloud.conflict.kept': 'Local record kept.',
    'cloud.logout.confirm': 'Exit cloud mode? {0} unsynced sessions stay on this device and upload after the next unlock.',
    'cloud.logout.done': 'Exited cloud mode.',
    'cloud.net.online': 'online',
    'cloud.net.offline': 'offline',
    'cloud.net.cloud': 'cloud',
    'workout.new.confirm': 'An unfinished workout exists; starting a new one discards it. Continue?',
    'workout.no.sets': 'Complete at least one set.',
    'workout.saved': 'Saved locally.',
    'workout.empty': 'No active workout.',
    'workout.discard.confirm': 'Discard the current draft?',
    'today.resume': 'Resume unfinished workout'
  }
};

const lang = (navigator.language || 'en').toLowerCase().startsWith('zh') ? 'zh' : 'en';
function t(key, ...args) {
  let text = (I18N[lang] && I18N[lang][key]) || I18N.en[key] || key;
  args.forEach((value, index) => { text = text.replace('{' + index + '}', value); });
  return text;
}
const el = (id) => document.getElementById(id);
function setText(id, text) { const node = el(id); if (node) node.textContent = text == null ? '' : String(text); }
function setHidden(id, hidden) { const node = el(id); if (node) node.hidden = !!hidden; }

const state = {
  adapter: null, transport: null, engine: null, session: null, account: null,
  workspaces: [], workspace: null, ready: false, draft: null, schedules: [], selectedWorkoutId: null,
  syncing: false, lastSummary: null, activeScreen: 'today', timer: null, restTimer: null, restEndsAt: 0
};

function applyI18n() {
  document.querySelectorAll('[data-cloud-i18n]').forEach((node) => {
    node.textContent = t(node.getAttribute('data-cloud-i18n'));
  });
  document.documentElement.lang = lang === 'zh' ? 'zh-CN' : 'en';
}

function showScreen(name) {
  state.activeScreen = name;
  document.querySelectorAll('.screen').forEach((screen) => { screen.hidden = screen.id !== name + '-screen'; });
  const navMap = { today: 'today', workout: 'workout', progress: 'progress' };
  document.querySelectorAll('.bottomnav button').forEach((button) => {
    button.classList.toggle('active', button.dataset.screen === navMap[name]);
  });
  if (name === 'today') loadToday();
  if (name === 'workout') renderWorkout();
  if (name === 'progress') loadProgress();
}

function updateNet() {
  const online = navigator.onLine;
  const badge = el('net-status');
  if (!badge) return;
  badge.textContent = online ? (state.ready ? t('cloud.net.online') : t('cloud.net.cloud')) : t('cloud.net.offline');
  badge.classList.toggle('online', online && state.ready);
}

function friendlyError(error) {
  if (!error) return 'UNKNOWN';
  if (error.code) return error.code;
  if (error.name && error.name !== 'Error' && error.name !== 'SyncHttpError') return error.name;
  return 'HTTP_' + (error.status || 'NETWORK');
}

function isAuthError(error) {
  return !!error && (error.status === 401 || (error.status === 403 && error.code !== 'sync_not_enabled'));
}

function showUnlock(message) {
  state.ready = false;
  const keyVersion = state.engine && state.engine.keyVersion;
  setText('cloud-unlock-workspace', state.workspace ? state.workspace.name : '');
  setText('cloud-unlock-error', message || (keyVersion ? t('cloud.unlock.key', keyVersion) : ''));
  showScreen('cloud-unlock');
  updateNet();
}

function showLogin(message) {
  state.ready = false;
  state.workspace = null;
  if (state.engine) state.engine.clearKey();
  setText('cloud-login-error', message || '');
  showScreen('cloud-login');
  updateNet();
}

async function checkSession() {
  const session = await state.transport.session();
  if (!session || (session.authenticated !== true && session.loggedIn !== true)) return null;
  return session;
}

async function restoreAccount() {
  try {
    const session = await checkSession();
    if (!session) { showLogin(); return; }
    state.session = session;
    state.account = session.account || null;
    await store.setMeta(state.adapter, META.ACCOUNT, state.account);
    setText('cloud-account', state.account ? (state.account.name || state.account.email || '') : '');
    const payload = await state.transport.workspaces();
    state.workspaces = Array.isArray(payload && payload.workspaces) ? payload.workspaces : [];
    if (!state.workspaces.length) { renderWorkspaces(t('cloud.workspace.none')); return; }
    const stored = await store.getMeta(state.adapter, META.WORKSPACE, null);
    const preferred = stored && state.workspaces.find((item) => item.id === stored.id);
    const workspace = preferred || state.workspaces[0];
    renderWorkspaces('');
    await enterWorkspace(workspace);
  } catch (error) {
    if (error instanceof SyncHttpError && (error.status === 0 || error.status === 401)) {
      const stored = await store.getMeta(state.adapter, META.WORKSPACE, null);
      const keyMeta = await store.getMeta(state.adapter, META.SYNC_KEY, null);
      if (error.status === 401) { showLogin(t('cloud.sync.auth')); return; }
      if (stored && keyMeta && keyMeta.workspaceId === stored.id && state.engine.restoreKeyFromMeta(keyMeta)) {
        state.workspaces = [stored];
        await enterWorkspace(stored, { offline: true });
        return;
      }
      showLogin(t('cloud.login.offline'));
      return;
    }
    showLogin(t('cloud.login.failed') + ' ' + friendlyError(error));
  }
}

function renderWorkspaces(errorText) {
  const box = el('cloud-workspaces');
  if (!box) return;
  box.innerHTML = '';
  for (const workspace of state.workspaces) {
    const card = document.createElement('div');
    card.className = 'card';
    const label = document.createElement('div');
    label.className = 'label';
    label.textContent = workspace.name || workspace.id;
    const role = document.createElement('div');
    role.className = 'value';
    role.textContent = workspace.role || '';
    const button = document.createElement('button');
    button.className = 'primary';
    button.textContent = lang === 'zh' ? '选择' : 'Select';
    button.addEventListener('click', () => { enterWorkspace(workspace); });
    card.appendChild(label); card.appendChild(role); card.appendChild(button);
    box.appendChild(card);
  }
  setText('cloud-workspace-error', errorText || '');
  showScreen('cloud-workspace');
  updateNet();
}

async function enterWorkspace(workspace, options = {}) {
  state.workspace = workspace;
  state.engine.setWorkspace(workspace.id);
  await store.setMeta(state.adapter, META.WORKSPACE, {
    id: workspace.id, name: workspace.name || workspace.id, role: workspace.role || null,
    updatedAt: new Date().toISOString()
  });
  await restoreDraft();
  const keyMeta = await store.getMeta(state.adapter, META.SYNC_KEY, null);
  const restored = keyMeta && keyMeta.workspaceId === workspace.id && state.engine.restoreKeyFromMeta(keyMeta);
  state.ready = !!restored;
  if (!state.ready) { showUnlock(); return; }
  await loadToday();
  showScreen('today');
  updateNet();
  if (!options.offline && navigator.onLine) {
    syncNow(false).catch(() => {});
  } else {
    refreshStatus().catch(() => {});
  }
}

async function unlockCloud() {
  const button = el('cloud-unlock');
  const credential = (el('cloud-credential').value || '').trim();
  setText('cloud-unlock-error', '');
  if (!credential) { setText('cloud-unlock-error', t('cloud.unlock.wrong')); return; }
  if (button) button.disabled = true;
  setText('cloud-unlock-error', t('cloud.unlock.working'));
  try {
    await state.engine.unlock({ workspaceId: state.workspace.id, credential });
    state.ready = true;
    await store.setMeta(state.adapter, META.WORKSPACE, {
      id: state.workspace.id, name: state.workspace.name || state.workspace.id,
      role: state.workspace.role || null, updatedAt: new Date().toISOString()
    });
    setText('cloud-unlock-error', '');
    if (el('cloud-credential')) el('cloud-credential').value = '';
    await loadToday();
    showScreen('today');
    updateNet();
    await syncNow(true);
  } catch (error) {
    if (error instanceof SyncHttpError && error.status === 0) setText('cloud-unlock-error', t('cloud.unlock.network'));
    else if (error.code === 'NO_ENVELOPE') setText('cloud-unlock-error', t('cloud.unlock.noenvelope'));
    else if (error.code === 'INVALID_CREDENTIAL') setText('cloud-unlock-error', t('cloud.unlock.wrong'));
    else setText('cloud-unlock-error', t('cloud.unlock.wrong') + ' (' + friendlyError(error) + ')');
  } finally {
    if (button) button.disabled = false;
  }
}

async function refreshStatus() {
  if (!state.engine || !state.workspace) { setText('cloud-sync-detail', ''); return null; }
  let status = null;
  try { status = await state.engine.status(); } catch (error) { status = null; }
  if (!status) { setText('cloud-sync-detail', ''); return null; }
  const summary = status.outbox || { pending: 0, failed: 0, conflict: 0, synced: 0, total: 0 };
  let text = t('cloud.sync.idle');
  if (!navigator.onLine) text = t('cloud.sync.offline') + (summary.pending ? ' · ' + t('cloud.sync.pending', summary.pending) : '');
  else if (summary.conflict > 0) text = t('cloud.sync.conflict', summary.conflict);
  else if (summary.failed > 0) text = t('cloud.sync.failed', summary.failed);
  else if (summary.pending > 0) text = t('cloud.sync.pending', summary.pending);
  else if (status.lastSync && status.lastSync.at) text = t('cloud.sync.done');
  setStatusText(text);
  const panel = el('cloud-panel');
  if (panel) panel.hidden = false;
  setText('cloud-workspace-name', state.workspace.name || state.workspace.id);
  const lastSyncText = status.lastSync && status.lastSync.at ? new Date(status.lastSync.at).toLocaleString() : '—';
  setText('cloud-key-info', t('cloud.panel.key', status.keyVersion || '-', status.cursor || 0));
  setText('cloud-panel-lastsync', t('cloud.panel.lastSync', lastSyncText));
  renderConflicts(status.conflictRows || []);
  return status;
}

function setStatusText(text) {
  setText('sync-status', text);
  setText('cloud-sync-detail', text);
}

async function loadToday() {
  if (!state.workspace) return;
  const today = model.localDateText();
  setText('today-date', today);
  const rows = await store.listSchedules(state.adapter, { workspaceId: state.workspace.id });
  state.schedules = model.collectSchedulesForDate(rows, today);
  const cards = el('today-cards');
  if (cards) {
    cards.innerHTML = '';
    for (const row of state.schedules) {
      const schedule = row.schedule || {};
      const card = document.createElement('div');
      card.className = 'card';
      const label = document.createElement('div');
      label.className = 'label';
      label.textContent = schedule.name || schedule.planName || row.workoutId;
      const value = document.createElement('div');
      value.className = 'value';
      const setCount = (schedule.exercises || []).reduce((total, exercise) => total + ((exercise.sets && exercise.sets.length) || 0), 0);
      value.textContent = t('cloud.today.sets', setCount, row.revision == null ? '-' : row.revision);
      card.appendChild(label); card.appendChild(value);
      cards.appendChild(card);
    }
    if (!state.schedules.length) {
      const note = document.createElement('p');
      note.className = 'muted';
      note.textContent = t('cloud.today.none');
      cards.appendChild(note);
    }
  }
  const select = el('workout-choice');
  if (select) {
    select.innerHTML = '';
    if (state.schedules.length > 1) {
      state.schedules.forEach((row) => {
        const option = document.createElement('option');
        option.value = row.schedule.workoutId || row.workoutId;
        option.textContent = (row.schedule.name || row.schedule.planName || row.workoutId) + ' · rev ' + row.revision;
        select.appendChild(option);
      });
      select.hidden = false;
      state.selectedWorkoutId = select.value;
      select.onchange = () => { state.selectedWorkoutId = select.value; };
    } else {
      select.hidden = true;
      state.selectedWorkoutId = state.schedules.length ? (state.schedules[0].schedule.workoutId || state.schedules[0].workoutId) : null;
    }
  }
  setText('today-note', state.schedules.length
    ? (navigator.onLine ? t('cloud.today.source') : t('cloud.today.offline'))
    : t('cloud.today.none'));
  const start = el('start-workout');
  if (start) start.disabled = state.schedules.length === 0;
  const resume = el('resume-workout');
  if (resume) {
    resume.hidden = !state.draft;
    resume.textContent = t('today.resume');
  }
  await refreshStatus();
}

async function restoreDraft() {
  try {
    const drafts = await state.adapter.getAll('drafts');
    const workspaceId = state.workspace && state.workspace.id;
    state.draft = (drafts || []).find((draft) => draft && (!draft.workspaceId || !workspaceId || draft.workspaceId === workspaceId)) || null;
  } catch (error) { state.draft = null; }
}

async function startWorkout() {
  if (!state.schedules.length) { setText('workout-message', t('cloud.today.none')); return; }
  if (state.draft && !window.confirm(t('workout.new.confirm') || 'Discard unfinished workout?')) return;
  const selected = state.selectedWorkoutId;
  const row = state.schedules.find((item) => (item.schedule.workoutId || item.workoutId) === selected) || state.schedules[0];
  const draft = model.scheduleToDraft(row.schedule);
  draft.workspaceId = state.workspace.id;
  await state.adapter.put('drafts', draft);
  state.draft = draft;
  renderWorkout();
  showScreen('workout');
}

async function saveDraft() {
  if (!state.draft) return;
  state.draft.updatedAt = new Date().toISOString();
  await state.adapter.put('drafts', state.draft);
}

function startRest(seconds) {
  const duration = Number(seconds) > 0 ? Number(seconds) : 90;
  state.restEndsAt = Date.now() + duration * 1000;
  const timer = el('rest-timer');
  if (!timer) return;
  timer.hidden = false;
  if (state.restTimer) clearInterval(state.restTimer);
  const tick = () => {
    const left = Math.max(0, Math.round((state.restEndsAt - Date.now()) / 1000));
    timer.textContent = (lang === 'zh' ? '休息 ' : 'Rest ') + Math.floor(left / 60) + ':' + String(left % 60).padStart(2, '0');
    if (left <= 0) { clearInterval(state.restTimer); timer.hidden = true; if (navigator.vibrate) navigator.vibrate(200); }
  };
  tick();
  state.restTimer = setInterval(tick, 250);
}

function renderWorkout() {
  const list = el('exercise-list');
  if (!list) return;
  list.innerHTML = '';
  if (!state.draft) { setText('workout-message', t('workout.empty') || 'No active workout.'); return; }
  setText('workout-plan', (state.draft.name || state.draft.planName || '') + ' · ' + state.draft.date);
  setText('workout-message', t('cloud.workout.local'));
  state.draft.exercises.forEach((exercise) => {
    const box = document.createElement('section');
    box.className = 'exercise';
    const title = document.createElement('h2');
    title.textContent = exercise.name;
    box.appendChild(title);
    exercise.sets.forEach((set, setIndex) => {
      const row = document.createElement('div');
      row.className = 'set-row';
      const index = document.createElement('span');
      index.className = 'set-index';
      index.textContent = String(setIndex + 1);
      const done = document.createElement('input');
      done.type = 'checkbox'; done.checked = !!set.done;
      const weight = document.createElement('input');
      weight.type = 'number'; weight.inputMode = 'decimal'; weight.min = '0'; weight.step = '0.5';
      weight.value = set.weightKg;
      const reps = document.createElement('input');
      reps.type = 'number'; reps.inputMode = 'numeric'; reps.min = '0'; reps.step = '1';
      reps.value = set.reps;
      weight.addEventListener('change', () => { set.weightKg = Number(weight.value) || 0; saveDraft(); });
      reps.addEventListener('change', () => { set.reps = Math.max(0, Math.round(Number(reps.value) || 0)); saveDraft(); });
      done.addEventListener('change', () => {
        set.done = done.checked;
        set.completedAt = done.checked ? new Date().toISOString() : null;
        saveDraft();
        if (done.checked) startRest(set.restSeconds);
      });
      row.appendChild(index); row.appendChild(done); row.appendChild(weight); row.appendChild(reps);
      box.appendChild(row);
    });
    list.appendChild(box);
  });
}

async function finishWorkout() {
  if (!state.draft) return;
  if (!state.draft.exercises.some((exercise) => exercise.sets.some((set) => set.done))) {
    setText('workout-message', t('workout.no.sets') || 'Complete at least one set.');
    return;
  }
  const button = el('finish-workout');
  if (button) button.disabled = true;
  try {
    const deviceId = await state.engine.ensureDeviceId();
    const session = model.draftToSession(state.draft, { deviceId });
    await state.engine.enqueueSessionFromPlaintext({ session, draftId: state.draft.id });
    state.draft = null;
    if (state.restTimer) clearInterval(state.restTimer);
    setHidden('rest-timer', true);
    setText('workout-message', t('workout.saved') || 'Saved.');
    showScreen('progress');
    await syncNow(false);
  } catch (error) {
    setText('workout-message', t('cloud.sync.error', friendlyError(error)));
  } finally {
    if (button) button.disabled = false;
  }
}

async function loadProgress() {
  if (!state.workspace) return;
  const cards = el('progress-cards');
  if (cards) cards.innerHTML = '';
  const sessions = (await state.adapter.getAll('sessions')).filter((row) => !row.workspaceId || row.workspaceId === state.workspace.id);
  const status = await refreshStatus();
  const summary = status && status.outbox ? status.outbox : { pending: 0, failed: 0, conflict: 0, synced: 0, total: 0 };
  if (cards) {
    const add = (label, value) => {
      const card = document.createElement('div');
      card.className = 'card';
      const labelNode = document.createElement('div'); labelNode.className = 'label'; labelNode.textContent = label;
      const valueNode = document.createElement('div'); valueNode.className = 'value'; valueNode.textContent = String(value);
      card.appendChild(labelNode); card.appendChild(valueNode); cards.appendChild(card);
    };
    add(t('cloud.progress.local'), sessions.length);
    add(t('cloud.progress.pending'), summary.pending + summary.failed);
    add(t('cloud.progress.synced'), summary.synced);
    add(t('cloud.progress.conflict'), summary.conflict);
    if (!sessions.length) {
      const note = document.createElement('p');
      note.className = 'muted';
      note.textContent = t('cloud.progress.empty');
      cards.appendChild(note);
    }
  }
  if (status) renderConflicts(status.conflictRows || []);
}

function renderConflicts(rows) {
  const box = el('conflict-list');
  if (!box) return;
  box.innerHTML = '';
  for (const conflict of rows) {
    const card = document.createElement('div');
    card.className = 'card conflict';
    const label = document.createElement('div');
    label.className = 'label';
    if (conflict.kind === 'SCHEDULE') {
      label.textContent = t('cloud.conflict.schedule', conflict.entityId, conflict.revision);
    } else {
      label.textContent = t('cloud.conflict.outbox', conflict.entityId || conflict.id);
    }
    card.appendChild(label);
    const row = document.createElement('div');
    row.className = 'row';
    if (conflict.kind === 'SCHEDULE') {
      const adopt = document.createElement('button');
      adopt.textContent = t('cloud.conflict.adopt');
      adopt.addEventListener('click', async () => {
        try { await store.adoptConflict(state.adapter, conflict.id); await loadToday(); await loadProgress(); }
        catch (error) { setText('sync-status', friendlyError(error)); }
      });
      row.appendChild(adopt);
    }
    const dismiss = document.createElement('button');
    dismiss.textContent = t('cloud.conflict.dismiss');
    dismiss.addEventListener('click', async () => {
      await store.dismissConflict(state.adapter, conflict.id);
      await loadProgress();
    });
    row.appendChild(dismiss);
    card.appendChild(row);
    box.appendChild(card);
  }
}

async function syncNow(manual) {
  if (!state.engine) return null;
  if (!state.ready) { showUnlock(); return null; }
  if (state.syncing) return null;
  if (!navigator.onLine) { setStatusText(t('cloud.sync.offline')); updateNet(); return null; }
  state.syncing = true;
  setStatusText(t('cloud.sync.syncing'));
  try {
    const summary = await state.engine.syncNow({ manual: !!manual });
    state.lastSummary = summary;
    if (summary.authRequired) { showLogin(t('cloud.sync.auth')); return summary; }
    if (summary.syncDisabled) { setStatusText(t('cloud.sync.disabled')); return summary; }
    if (summary.offline) setStatusText(t('cloud.sync.offline'));
    await refreshStatus();
    if (state.activeScreen === 'today') await loadToday();
    if (state.activeScreen === 'progress') await loadProgress();
    return summary;
  } catch (error) {
    if (isAuthError(error)) { showLogin(t('cloud.sync.auth')); return null; }
    if (error && error.code === 'NEEDS_UNLOCK') { showUnlock(t('cloud.unlock.expired')); return null; }
    setStatusText(t('cloud.sync.error', friendlyError(error)));
    await refreshStatus();
    return null;
  } finally {
    state.syncing = false;
    updateNet();
  }
}

async function relock() {
  state.engine.clearKey();
  state.ready = false;
  await store.deleteMeta(state.adapter, META.SYNC_KEY);
  await store.deleteMeta(state.adapter, META.PENDING_ACK);
  await store.deleteMeta(state.adapter, META.ENVELOPE);
  showUnlock();
}

async function logoutCloud() {
  let pending = 0;
  try { const status = await state.engine.status(); pending = (status.outbox.pending || 0) + (status.outbox.failed || 0); } catch (error) { pending = 0; }
  if (pending > 0 && !window.confirm(t('cloud.logout.confirm', pending))) return;
  state.engine.clearKey();
  state.ready = false;
  for (const key of [META.SYNC_KEY, META.PENDING_ACK, META.CURSOR, META.ENVELOPE, META.WORKSPACE, META.ACCOUNT, META.LAST_ERROR, META.LAST_SYNC]) {
    await store.deleteMeta(state.adapter, key);
  }
  try { await state.transport.logout(); } catch (error) { /* BFF 退出失败不阻塞 */ }
  window.location.reload();
}

function registerServiceWorker() {
  if ('serviceWorker' in navigator) navigator.serviceWorker.register('sw.js').catch(() => {});
}

function bindDom() {
  applyI18n();
  const on = (id, event, handler) => { const node = el(id); if (node) node.addEventListener(event, handler); };
  on('cloud-login-refresh', 'click', () => { setText('cloud-login-error', t('cloud.login.checking')); restoreAccount(); });
  on('cloud-unlock', 'click', unlockCloud);
  on('cloud-back-workspaces', 'click', () => { state.workspaces.length ? renderWorkspaces('') : restoreAccount(); });
  on('cloud-workspace-back', 'click', () => { logoutCloud(); });
  on('start-workout', 'click', startWorkout);
  on('resume-workout', 'click', () => showScreen('workout'));
  on('finish-workout', 'click', finishWorkout);
  on('discard-workout', 'click', async () => {
    if (!state.draft || !window.confirm(t('workout.discard.confirm') || 'Discard?')) return;
    await state.adapter.delete('drafts', state.draft.id);
    state.draft = null;
    showScreen('today');
  });
  on('sync-now', 'click', () => syncNow(true));
  on('cloud-relock', 'click', relock);
  on('cloud-logout', 'click', logoutCloud);
  document.querySelectorAll('.bottomnav button').forEach((button) => {
    button.addEventListener('click', () => {
      if (!state.ready) { showUnlock(); return; }
      showScreen(button.dataset.screen);
    });
  });
  window.addEventListener('online', () => { updateNet(); syncNow(false).catch(() => {}); });
  window.addEventListener('offline', updateNet);
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'visible') { updateNet(); syncNow(false).catch(() => {}); }
  });
}

export async function bootCloud() {
  bindDom();
  state.adapter = store.createIdbAdapter();
  state.transport = createBffTransport();
  state.engine = createSyncEngine({ adapter: state.adapter, transport: state.transport });
  registerServiceWorker();
  updateNet();
  await restoreAccount();
  if (state.timer) clearInterval(state.timer);
  state.timer = setInterval(() => {
    if (document.visibilityState === 'visible') syncNow(false).catch(() => {});
  }, 30000);
  if (state.workspace && state.ready) {
    await loadToday();
    showScreen('today');
  }
}
