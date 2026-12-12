/* FitnessAnalyzer M5.5 PWA: date-safe, prescription-driven, atomic IndexedDB + outbox sync. */
(() => {
  'use strict';
  const API = '/api/v1';
  const TOKEN_KEY = 'fa.api.token';
  const DEVICE_KEY = 'fa.api.device';
  const PLAN_KEY = 'fa.cached.plan';
  const PRESCRIPTION_PREFIX = 'fa.cached.prescription.';
  const I18N = {
    zh: {
      'pair.title':'连接电脑', 'pair.hint':'在电脑设置 → 手机 API 中启动服务并生成一次性配对码。',
      'pair.code':'配对码', 'pair.device':'设备名称', 'pair.submit':'配对', 'pair.failed':'配对失败，请检查配对码。', 'pair.success':'配对成功',
      'today.title':'今日', 'today.start':'开始训练', 'today.resume':'继续未完成训练',
      'today.none':'今天没有安排训练处方，请先在电脑安排训练日程。', 'today.offline':'离线：显示缓存', 'today.failed':'暂时无法连接电脑。',
      'today.choose':'今天有多条训练日程，请选择要开始的一条。', 'today.candidate':'{0} · rev {1}',
      'workout.title':'专注训练', 'workout.finish':'完成训练', 'workout.discard':'放弃', 'workout.empty':'没有进行中的训练。',
      'workout.local':'本机保存，联网后自动同步；冲突不会覆盖电脑记录。', 'workout.no.sets':'至少完成一组才能结束。', 'workout.saved':'训练已保存在本机。',
      'workout.discard.confirm':'放弃当前草稿？', 'workout.new.confirm':'已有未完成训练，开始新训练会放弃旧草稿。继续？',
      'rest':'休息中', 'set':'第 {0} 组', 'reps':'次数', 'weight':'重量 kg', 'last':'上次 {0}'.replace('{0}','{date}'),
      'progress.title':'进展', 'progress.local':'本机记录', 'progress.server':'电脑记录', 'progress.pending':'待同步', 'progress.conflict':'同步冲突', 'progress.empty':'暂无训练记录',
      'progress.sync':'立即同步', 'progress.syncing':'同步中…', 'progress.synced':'同步完成', 'progress.offline':'离线，稍后自动重试', 'progress.failed':'同步失败', 'progress.retry':'重试', 'progress.auth':'需要重新配对', 'progress.conflict.detail':'冲突：{0}',
      'progress.keep.local':'保留本机记录', 'progress.export':'导出本机记录', 'progress.conflict.kept':'已保留本机记录，不会覆盖电脑端。',
      'progress.compare':'电脑端同日已有 {0} 组 / {1} kg', 'nav.today':'今日', 'nav.workout':'训练', 'nav.progress':'进展',
      'card.calories':'今日热量', 'card.protein':'蛋白质 g', 'card.sets':'组数', 'card.weight':'最近体重 kg'
    },
    en: {
      'pair.title':'Connect to desktop', 'pair.hint':'Start Settings → Mobile API and generate a one-time pairing code.',
      'pair.code':'Pairing code', 'pair.device':'Device name', 'pair.submit':'Pair', 'pair.failed':'Pairing failed; check code.', 'pair.success':'Paired',
      'today.title':'Today', 'today.start':'Start workout', 'today.resume':'Resume unfinished workout',
      'today.none':'No workout prescription for today; schedule one on the desktop first.', 'today.offline':'Offline: cached data', 'today.failed':'Cannot reach desktop.',
      'today.choose':'More than one workout is scheduled today. Choose one to start.', 'today.candidate':'{0} · rev {1}',
      'workout.title':'Focused workout', 'workout.finish':'Finish', 'workout.discard':'Discard', 'workout.empty':'No active workout.',
      'workout.local':'Saved locally; syncs when online. Conflicts never overwrite desktop records.', 'workout.no.sets':'Complete at least one set.', 'workout.saved':'Workout saved locally.',
      'workout.discard.confirm':'Discard the current draft?', 'workout.new.confirm':'An unfinished workout exists; starting a new one discards it. Continue?',
      'rest':'Rest', 'set':'Set {0}', 'reps':'Reps', 'weight':'Weight kg', 'last':'Last {date}',
      'progress.title':'Progress', 'progress.local':'Local records', 'progress.server':'Desktop records', 'progress.pending':'Pending sync', 'progress.conflict':'Conflicts', 'progress.empty':'No workouts yet',
      'progress.sync':'Sync now', 'progress.syncing':'Syncing…', 'progress.synced':'Sync complete', 'progress.offline':'Offline; will retry', 'progress.failed':'Sync failed', 'progress.retry':'Retry', 'progress.auth':'Re-pair required', 'progress.conflict.detail':'Conflict: {0}',
      'progress.keep.local':'Keep local record', 'progress.export':'Export local record', 'progress.conflict.kept':'Kept locally; desktop record is untouched.',
      'progress.compare':'Desktop same date: {0} sets / {1} kg', 'nav.today':'Today', 'nav.workout':'Workout', 'nav.progress':'Progress',
      'card.calories':'Calories', 'card.protein':'Protein g', 'card.sets':'Sets', 'card.weight':'Latest weight kg'
    }
  };
  const lang = (navigator.language || 'en').toLowerCase().startsWith('zh') ? 'zh' : 'en';
  const t = (key, ...args) => {
    let text = (I18N[lang] && I18N[lang][key]) || I18N.en[key] || key;
    args.forEach((value, index) => { text = text.replace('{' + index + '}', value).replace('{date}', value); });
    return text;
  };
  const el = (id) => document.getElementById(id);
  const token = () => localStorage.getItem(TOKEN_KEY);
  const uuid = () => (crypto.randomUUID ? crypto.randomUUID() : 'id-' + Date.now() + '-' + Math.random().toString(16).slice(2));
  const isoNow = () => new Date().toISOString();
  function localDate(date = new Date()) {
    const year = date.getFullYear();
    const month = String(date.getMonth() + 1).padStart(2, '0');
    const day = String(date.getDate()).padStart(2, '0');
    return year + '-' + month + '-' + day;
  }
  function addDays(dateText, days) {
    const parts = dateText.split('-').map(Number);
    const local = new Date(parts[0], parts[1] - 1, parts[2]);
    local.setDate(local.getDate() + days);
    return localDate(local);
  }
  async function sha256(text) {
    const bytes = new TextEncoder().encode(text);
    const digest = await crypto.subtle.digest('SHA-256', bytes);
    return Array.from(new Uint8Array(digest)).map((b) => b.toString(16).padStart(2, '0')).join('');
  }
  function applyI18n() {
    document.querySelectorAll('[data-i18n]').forEach((node) => { node.textContent = t(node.getAttribute('data-i18n')); });
    document.documentElement.lang = lang === 'zh' ? 'zh-CN' : 'en';
  }
  async function api(path, options = {}) {
    const headers = Object.assign({ 'Accept': 'application/json' }, options.headers || {});
    if (token()) headers['Authorization'] = 'Bearer ' + token();
    if (options.body) headers['Content-Type'] = 'application/json';
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), options.timeoutMs || 20000);
    try {
      const response = await fetch(API + path, Object.assign({}, options, { headers, signal: controller.signal }));
      if (response.status === 401) { localStorage.removeItem(TOKEN_KEY); localStorage.removeItem(DEVICE_KEY); }
      if (!response.ok) {
        const error = new Error('HTTP_' + response.status); error.status = response.status;
        try { error.body = await response.json(); } catch (ignored) { error.body = null; }
        throw error;
      }
      return response.json();
    } finally { clearTimeout(timer); }
  }

  function openDb() {
    return new Promise((resolve, reject) => {
      const request = indexedDB.open('fitness-analyzer-mobile', 1);
      request.onupgradeneeded = () => {
        const db = request.result;
        if (!db.objectStoreNames.contains('drafts')) db.createObjectStore('drafts', { keyPath: 'id' });
        if (!db.objectStoreNames.contains('sessions')) db.createObjectStore('sessions', { keyPath: 'id' });
        if (!db.objectStoreNames.contains('outbox')) db.createObjectStore('outbox', { keyPath: 'id' });
      };
      request.onsuccess = () => resolve(request.result);
      request.onerror = () => reject(request.error);
    });
  }
  async function idbTx(stores, mode, action) {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(stores, mode);
      let result;
      try { result = action(tx); } catch (error) { db.close(); reject(error); return; }
      tx.oncomplete = () => { db.close(); resolve(result); };
      tx.onerror = () => { db.close(); reject(tx.error); };
      tx.onabort = () => { db.close(); reject(tx.error || new Error('ABORTED')); };
    });
  }
  async function idbGetAll(store) {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(store, 'readonly');
      const request = tx.objectStore(store).getAll();
      request.onsuccess = () => { db.close(); resolve(request.result || []); };
      request.onerror = () => { db.close(); reject(request.error); };
    });
  }
  async function idbGet(store, key) {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(store, 'readonly');
      const request = tx.objectStore(store).get(key);
      request.onsuccess = () => { db.close(); resolve(request.result || null); };
      request.onerror = () => { db.close(); reject(request.error); };
    });
  }

  let activeScreen = 'today';
  let currentDraft = null;
  let currentPrescription = null;
  let restInterval = null;
  let restEndsAt = 0;
  let syncing = false;

  function showScreen(name) {
    activeScreen = name;
    document.querySelectorAll('.screen').forEach((screen) => { screen.hidden = screen.id !== name + '-screen'; });
    document.querySelectorAll('.bottomnav button').forEach((button) => {
      button.classList.toggle('active', button.dataset.screen === name);
    });
    if (name === 'today') loadToday();
    if (name === 'workout') renderWorkout();
    if (name === 'progress') loadProgress();
  }

  async function pair() {
    const code = (el('pair-code').value || '').toUpperCase().replace(/[^A-Z0-9]/g, '');
    el('pair-error').textContent = '';
    try {
      const result = await api('/pair', { method: 'POST', body: JSON.stringify({
        code, deviceName: el('device-name').value || 'Phone' }) });
      localStorage.setItem(TOKEN_KEY, result.token);
      localStorage.setItem(DEVICE_KEY, result.device.id);
      el('pair-error').textContent = t('pair.success');
      showScreen('today');
      syncOutbox();
    } catch (error) {
      el('pair-error').textContent = t('pair.failed');
    }
  }

  function card(label, value) {
    return '<div class="card"><div class="label">' + label + '</div><div class="value">' + value + '</div></div>';
  }
  function prescriptionKey(date, workoutId) { return PRESCRIPTION_PREFIX + date + (workoutId ? '.' + workoutId : ''); }
  function readCachedPrescription(date, workoutId) {
    try { return JSON.parse(localStorage.getItem(prescriptionKey(date, workoutId)) || 'null'); } catch (error) { return null; }
  }
  function cachePrescription(date, workoutId, prescription) { localStorage.setItem(prescriptionKey(date, workoutId), JSON.stringify(prescription)); }

  async function loadPrescription(date, workoutId) {
    const suffix = workoutId ? '&workoutId=' + encodeURIComponent(workoutId) : '';
    try {
      const prescription = await api('/training/prescription?date=' + date + suffix);
      cachePrescription(date, workoutId, prescription);
      return prescription;
    } catch (error) {
      return readCachedPrescription(date, workoutId);
    }
  }

  function renderWorkoutChoices(prescription) {
    const select = el('workout-choice');
    select.innerHTML = '';
    if (!prescription || !prescription.selectionRequired || !prescription.candidates.length) {
      select.hidden = true;
      return;
    }
    prescription.candidates.forEach((candidate) => {
      const option = document.createElement('option');
      option.value = candidate.workoutId;
      option.textContent = t('today.candidate', candidate.name || candidate.focus || candidate.workoutId,
        candidate.revision);
      select.appendChild(option);
    });
    select.hidden = false;
    select.onchange = async () => {
      currentPrescription = await loadPrescription(localDate(), select.value);
      applyPrescriptionState(currentPrescription, localDate());
    };
  }

  function applyPrescriptionState(prescription, date) {
    const available = prescription && prescription.available;
    el('start-workout').disabled = !available;
    const note = el('today-note');
    if (prescription && prescription.selectionRequired) {
      note.textContent = t('today.choose');
      renderWorkoutChoices(prescription);
      return;
    }
    el('workout-choice').hidden = true;
    if (!available) {
      note.textContent = t('today.none');
    } else {
      note.textContent = t('workout.local');
      el('workout-plan').textContent = (prescription.name || prescription.planName || '') + ' · ' + date;
    }
  }

  async function loadToday() {
    if (!token()) { showScreen('pair'); return; }
    const date = localDate();
    const cards = el('today-cards');
    cards.innerHTML = '';
    try {
      const todayData = await api('/today');
      el('today-date').textContent = todayData.date;
      cards.innerHTML = card(t('card.calories'), Math.round(todayData.diet.caloriesKcal || 0))
        + card(t('card.protein'), Math.round(todayData.diet.proteinG || 0))
        + card(t('card.sets'), todayData.training.setCount || 0)
        + card(t('card.weight'), todayData.latestWeight.kg == null ? '—' : todayData.latestWeight.kg);
    } catch (error) {
      el('today-date').textContent = token() ? t('today.offline') : '';
    }
    currentPrescription = await loadPrescription(date);
    applyPrescriptionState(currentPrescription, date);
    const resume = el('resume-workout');
    if (currentDraft) { resume.hidden = false; resume.textContent = t('today.resume'); } else { resume.hidden = true; }
  }

  async function startWorkout() {
    if (currentDraft && !window.confirm(t('workout.new.confirm'))) return;
    const date = localDate();
    let prescription = currentPrescription || await loadPrescription(date);
    if (prescription && prescription.selectionRequired) {
      const selected = el('workout-choice').value;
      if (!selected) {
        el('workout-message').textContent = t('today.choose');
        return;
      }
      prescription = await loadPrescription(date, selected);
      currentPrescription = prescription;
      applyPrescriptionState(prescription, date);
    }
    if (!prescription || !prescription.available || !prescription.exercises.length) {
      el('workout-message').textContent = t('today.none');
      return;
    }
    const draft = {
      id: 'draft-' + uuid(), clientId: uuid(), revision: 1,
      date, workoutId: prescription.workoutId, planName: prescription.planName,
      planVersionId: prescription.planVersionId, planRevision: prescription.revision,
      scheduledDate: prescription.scheduledDate,
      name: prescription.name, startedAt: isoNow(),
      exercises: prescription.exercises.map((exercise) => ({
        exerciseId: exercise.exerciseId, name: exercise.name, lastPerformance: exercise.lastPerformance,
        sets: (exercise.plannedSets || []).map((set) => ({
          weightKg: set.weightKg == null ? 0 : set.weightKg, reps: set.reps == null ? 0 : set.reps,
          done: false, clientId: uuid(), uuid: uuid(), revision: 1,
          restSeconds: set.restSeconds, warmup: !!set.warmup
        }))
      }))
    };
    await idbTx(['drafts'], 'readwrite', (tx) => tx.objectStore('drafts').put(draft));
    currentDraft = draft;
    renderWorkout();
    showScreen('workout');
  }

  async function saveDraft() {
    if (!currentDraft) return;
    currentDraft.revision = (currentDraft.revision || 1) + 1;
    currentDraft.updatedAt = isoNow();
    await idbTx(['drafts'], 'readwrite', (tx) => tx.objectStore('drafts').put(currentDraft));
  }

  function startRest(seconds) {
    const duration = Number(seconds) > 0 ? Number(seconds) : 90;
    restEndsAt = Date.now() + duration * 1000;
    const timer = el('rest-timer'); timer.hidden = false; clearer();
    const tick = () => {
      const left = Math.max(0, Math.round((restEndsAt - Date.now()) / 1000));
      timer.textContent = t('rest') + ' ' + Math.floor(left / 60) + ':' + String(left % 60).padStart(2, '0');
      if (left <= 0) { clearInterval(restInterval); timer.hidden = true; if (navigator.vibrate) navigator.vibrate(200); }
    };
    tick(); restInterval = setInterval(tick, 250);
  }
  function clearer() { if (restInterval) clearInterval(restInterval); }

  function renderWorkout() {
    const list = el('exercise-list'); list.innerHTML = '';
    if (!currentDraft) { el('workout-message').textContent = t('workout.empty'); return; }
    el('workout-plan').textContent = (currentDraft.name || currentDraft.planName) + ' · ' + currentDraft.date;
    el('workout-message').textContent = t('workout.local');
    currentDraft.exercises.forEach((exercise) => {
      const box = document.createElement('section'); box.className = 'exercise';
      const title = document.createElement('h2');
      title.textContent = exercise.name + (exercise.lastPerformance && exercise.lastPerformance.available
        ? ' · ' + t('last', exercise.lastPerformance.date) + ' ' + exercise.lastPerformance.topWeightKg + 'kg×' + exercise.lastPerformance.reps : '');
      box.appendChild(title);
      exercise.sets.forEach((set, setIndex) => {
        const row = document.createElement('div'); row.className = 'set-row';
        row.innerHTML = '<span class="set-index">' + (setIndex + 1) + '</span>';
        const done = document.createElement('input'); done.type = 'checkbox'; done.checked = !!set.done;
        const weight = document.createElement('input'); weight.type = 'number'; weight.inputMode = 'decimal';
        weight.min = '0'; weight.step = '0.5'; weight.value = set.weightKg; weight.setAttribute('aria-label', t('weight'));
        const reps = document.createElement('input'); reps.type = 'number'; reps.inputMode = 'numeric';
        reps.min = '0'; reps.step = '1'; reps.value = set.reps; reps.setAttribute('aria-label', t('reps'));
        row.appendChild(done); row.appendChild(weight); row.appendChild(reps);
        weight.addEventListener('change', () => { set.weightKg = Number(weight.value) || 0; saveDraft(); });
        reps.addEventListener('change', () => { set.reps = Math.max(0, Math.round(Number(reps.value) || 0)); saveDraft(); });
        done.addEventListener('change', () => {
          set.done = done.checked;
          set.completedAt = done.checked ? isoNow() : null;
          saveDraft();
          if (done.checked) startRest(set.restSeconds);
        });
        box.appendChild(row);
      });
      list.appendChild(box);
    });
  }

  const nullIfEmpty = (value) => (value == null || String(value).trim() === '') ? null : String(value).trim();
  const timestampOrNull = (value) => value ? new Date(value).toISOString() : null;

  function canonicalPayload(payload) {
    return {
      clientId: String(payload.clientId || '').trim(),
      revision: Number(payload.revision),
      date: payload.date,
      planName: nullIfEmpty(payload.planName),
      workoutId: nullIfEmpty(payload.workoutId),
      planVersionId: nullIfEmpty(payload.planVersionId),
      planRevision: payload.planRevision == null ? null : Number(payload.planRevision),
      title: nullIfEmpty(payload.title),
      startedAt: timestampOrNull(payload.startedAt),
      endedAt: timestampOrNull(payload.endedAt),
      zoneId: nullIfEmpty(payload.zoneId),
      exercises: payload.exercises.map((exercise) => ({
        name: exercise.name,
        sets: exercise.sets.map((set) => ({
          weightKg: Number(set.weightKg) || 0, reps: Math.round(Number(set.reps) || 0),
          completed: !!set.completed,
          clientId: nullIfEmpty(set.clientId), uuid: nullIfEmpty(set.uuid),
          revision: Number(set.revision || 1),
          completedAt: set.completed ? timestampOrNull(set.completedAt) : null,
          rpe: set.rpe == null ? null : Number(set.rpe),
          rir: set.rir == null ? null : Number(set.rir)
        }))
      }))
    };
  }

  async function buildPayload(draft) {
    const clientId = draft.clientId || uuid();
    const endedAt = isoNow();
    const payload = {
      clientId, revision: 1, date: draft.date, planName: draft.planName,
      workoutId: draft.workoutId, planVersionId: draft.planVersionId, planRevision: draft.planRevision,
      title: nullIfEmpty(draft.name || draft.planName),
      startedAt: draft.startedAt, endedAt,
      zoneId: (Intl.DateTimeFormat().resolvedOptions().timeZone || null),
      exercises: draft.exercises.map((exercise) => ({
        name: exercise.name,
        sets: exercise.sets.filter((set) => set.done && Math.round(Number(set.reps) || 0) !== 0)
          .map((set) => ({
            weightKg: Number(set.weightKg) || 0, reps: Math.round(Number(set.reps) || 0),
            completed: true, clientId: set.clientId, uuid: set.uuid, revision: set.revision || 1,
            completedAt: timestampOrNull(set.completedAt),
            rpe: set.rpe == null ? null : Number(set.rpe),
            rir: set.rir == null ? null : Number(set.rir)
          }))
      })).filter((exercise) => exercise.sets.length > 0)
    };
    payload.payloadHash = await sha256(JSON.stringify(canonicalPayload(payload)));
    return payload;
  }

  async function finishWorkout() {
    if (!currentDraft) return;
    if (!currentDraft.exercises.some((exercise) => exercise.sets.some((set) => set.done))) {
      el('workout-message').textContent = t('workout.no.sets'); return;
    }
    const draft = currentDraft;
    const payload = await buildPayload(draft);
    const session = {
      id: payload.clientId, clientId: payload.clientId, date: payload.date,
      planName: payload.planName, workoutId: payload.workoutId, planVersionId: payload.planVersionId,
      startedAt: payload.startedAt, endedAt: payload.endedAt, payload, synced: false, syncState: 'PENDING'
    };
    const outbox = { id: payload.clientId, type: 'training_session', payload, attempts: 0,
      nextRetryAt: 0, lastError: null, createdAt: isoNow() };
    await idbTx(['drafts', 'sessions', 'outbox'], 'readwrite', (tx) => {
      tx.objectStore('sessions').put(session);
      tx.objectStore('outbox').put(outbox);
      tx.objectStore('drafts').delete(draft.id);
    });
    currentDraft = null; clearer(); el('rest-timer').hidden = true;
    el('workout-message').textContent = t('workout.saved');
    await syncOutbox(false);
    showScreen('progress');
  }

  const SYNC_STATE = { PENDING: 'PENDING', SYNCING: 'SYNCING', RETRY: 'RETRY', FAILED: 'FAILED', CONFLICT: 'CONFLICT' };
  let retryTimer = null;

  function syncStatusText(summary) {
    if (!navigator.onLine) return t('progress.offline');
    if (!token()) return t('pair.title');
    if (summary.conflict > 0) return t('progress.failed') + ' · ' + t('progress.conflict') + ' ' + summary.conflict;
    if (summary.failed > 0) return t('progress.failed') + ' ' + summary.failed;
    if (summary.pending > 0) return t('progress.pending') + ' ' + summary.pending;
    return t('progress.synced');
  }

  async function refreshSyncSummary() {
    const items = await idbGetAll('outbox');
    const summary = {
      pending: items.filter((item) => !item.conflict && item.syncState !== SYNC_STATE.FAILED).length,
      failed: items.filter((item) => item.syncState === SYNC_STATE.FAILED).length,
      conflict: items.filter((item) => item.conflict || item.syncState === SYNC_STATE.CONFLICT).length,
      total: items.length
    };
    const status = el('sync-status');
    if (status) status.textContent = syncStatusText(summary);
    return summary;
  }

  function scheduleSyncRetry() {
    if (retryTimer) { clearTimeout(retryTimer); retryTimer = null; }
    if (!token()) return;
    idbGetAll('outbox').then((items) => {
      const candidates = items.filter((item) => !item.conflict && item.syncState !== SYNC_STATE.FAILED)
        .map((item) => Number(item.nextRetryAt || 0)).filter((at) => at > 0);
      if (!candidates.length) return;
      const delay = Math.max(5000, Math.min(60000, Math.min(...candidates) - Date.now()));
      retryTimer = setTimeout(() => syncOutbox(false), delay);
    }).catch(() => {});
  }

  async function syncOutbox(manual) {
    if (syncing) return;
    if (!token()) { await refreshSyncSummary(); return; }
    if (!navigator.onLine) { await refreshSyncSummary(); return; }
    syncing = true;
    const status = el('sync-status'); if (status) status.textContent = t('progress.syncing');
    try {
      const items = (await idbGetAll('outbox')).sort((a, b) => (a.createdAt || '').localeCompare(b.createdAt || ''));
      for (const item of items) {
        if (item.conflict || item.syncState === SYNC_STATE.CONFLICT) continue;
        if (!manual && item.syncState === SYNC_STATE.FAILED) continue;
        if (!manual && (item.nextRetryAt || 0) > Date.now()) continue;
        item.syncState = SYNC_STATE.SYNCING;
        item.lastError = null;
        await idbTx(['outbox'], 'readwrite', (tx) => tx.objectStore('outbox').put(item));
        try {
          const result = await api('/training/sessions', { method: 'POST',
            body: JSON.stringify(item.payload), timeoutMs: 20000 });
          await idbTx(['sessions', 'outbox'], 'readwrite', (tx) => {
            const sessionStore = tx.objectStore('sessions');
            const request = sessionStore.get(item.id);
            request.onsuccess = () => {
              const local = request.result;
              if (local) {
                local.synced = true;
                local.syncState = 'SYNCED';
                local.serverSessionId = result.sessionId;
                local.syncedAt = result.serverSyncedAt;
                sessionStore.put(local);
              }
              tx.objectStore('outbox').delete(item.id);
            };
          });
        } catch (error) {
          item.lastError = (error.body && error.body.code)
            || (error.name === 'AbortError' ? 'TIMEOUT' : 'HTTP_' + (error.status || 'NETWORK'));
          if (error.status === 409) {
            item.conflict = true;
            item.syncState = SYNC_STATE.CONFLICT;
            item.nextRetryAt = 0;
          } else if (error.status === 401 || error.status === 403) {
            item.syncState = SYNC_STATE.FAILED;
            item.nextRetryAt = 0;
            item.authRequired = true;
          } else if (error.status >= 400 && error.status < 500) {
            item.syncState = SYNC_STATE.FAILED;
            item.nextRetryAt = 0;
          } else {
            item.attempts = (item.attempts || 0) + 1;
            const backoff = Math.min(300000, 5000 * Math.pow(2, Math.min(item.attempts, 6)));
            item.nextRetryAt = Date.now() + backoff;
            item.syncState = SYNC_STATE.RETRY;
          }
          await idbTx(['outbox'], 'readwrite', (tx) => tx.objectStore('outbox').put(item));
          if (error.status === 401) break;
        }
      }
    } finally {
      syncing = false;
      await refreshSyncSummary();
      scheduleSyncRetry();
    }
  }
  async function keepLocal(id) {
    if (!window.confirm(t('progress.conflict.kept'))) return;
    await idbTx(['sessions', 'outbox'], 'readwrite', (tx) => {
      const request = tx.objectStore('sessions').get(id);
      request.onsuccess = () => {
        const local = request.result;
        if (local) { local.syncState = 'LOCAL_ONLY'; local.synced = false; tx.objectStore('sessions').put(local); }
        tx.objectStore('outbox').delete(id);
      };
    });
    loadProgress();
  }

  async function exportLocal(id) {
    const item = await idbGet('outbox', id);
    const session = await idbGet('sessions', id);
    const blob = new Blob([JSON.stringify({ local: session, payload: item ? item.payload : null }, null, 2)],
      { type: 'application/json' });
    const anchor = document.createElement('a');
    anchor.href = URL.createObjectURL(blob);
    anchor.download = 'fitness-analyzer-local-' + id + '.json';
    anchor.click();
    setTimeout(() => URL.revokeObjectURL(anchor.href), 1000);
  }

  async function loadProgress() {
    const cards = el('progress-cards'); const conflictsBox = el('conflict-list');
    cards.innerHTML = ''; conflictsBox.innerHTML = '';
    const local = await idbGetAll('sessions');
    const outbox = await idbGetAll('outbox');
    let remote = [];
    if (token()) {
      try {
        const end = localDate(); const start = addDays(end, -30);
        const data = await api('/workouts?from=' + start + '&to=' + end);
        remote = data.sessions || [];
      } catch (error) { remote = []; }
    }
    const conflicts = outbox.filter((item) => item.conflict || item.syncState === SYNC_STATE.CONFLICT);
    const failed = outbox.filter((item) => !item.conflict && item.syncState === SYNC_STATE.FAILED);
    await refreshSyncSummary();
    cards.innerHTML = card(t('progress.local'), local.length) + card(t('progress.server'), remote.length)
      + card(t('progress.pending'), outbox.filter((item) => !item.conflict && item.syncState !== SYNC_STATE.FAILED).length)
      + card(t('progress.conflict'), conflicts.length + failed.length);
    conflicts.forEach((item) => {
      const remoteRow = remote.find((row) => row.date === item.payload.date);
      const box = document.createElement('div'); box.className = 'card conflict';
      box.innerHTML = '<div class="label">' + t('progress.conflict.detail', item.lastError)
        + (remoteRow ? ' · ' + t('progress.compare', remoteRow.setCount || 0, remoteRow.volumeKg || 0) : '') + '</div>';
      const keep = document.createElement('button'); keep.textContent = t('progress.keep.local');
      keep.addEventListener('click', () => keepLocal(item.id));
      const exportButton = document.createElement('button'); exportButton.textContent = t('progress.export');
      exportButton.addEventListener('click', () => exportLocal(item.id));
      const row = document.createElement('div'); row.className = 'row'; row.append(keep, exportButton);
      box.appendChild(row); conflictsBox.appendChild(box);
    });
    failed.forEach((item) => {
      const box = document.createElement('div'); box.className = 'card conflict';
      box.innerHTML = '<div class="label">' + (item.authRequired ? t('progress.auth') : t('progress.failed'))
        + ' · ' + (item.lastError || 'UNKNOWN') + '</div>';
      const retry = document.createElement('button'); retry.textContent = t('progress.retry');
      retry.addEventListener('click', () => { item.syncState = SYNC_STATE.RETRY; item.nextRetryAt = 0; idbTx(['outbox'], 'readwrite', (tx) => tx.objectStore('outbox').put(item)).then(() => syncOutbox(true)); });
      box.appendChild(retry); conflictsBox.appendChild(box);
    });
    if (!local.length && !remote.length) cards.insertAdjacentHTML('beforeend', '<p class="muted">' + t('progress.empty') + '</p>');
  }

  async function restoreDraft() {
    try { const drafts = await idbGetAll('drafts'); currentDraft = drafts[0] || null; } catch (error) { currentDraft = null; }
  }

  // 3.5-B 云模式：仅 /app/（官网 BFF 静态托管）或 ?mode=cloud 时启用；
  // .mjs 模块只在云模式动态加载，局域网 /mobile/（ApiServer 无 .mjs MIME）完全不受影响。
  function isCloudMode() {
    const path = window.location.pathname || '';
    if (path === '/app' || path.indexOf('/app/') === 0) return true;
    const params = new URLSearchParams(window.location.search || '');
    return params.get('mode') === 'cloud';
  }

  async function bootCloudMode() {
    document.querySelectorAll('.screen').forEach((screen) => { screen.hidden = true; });
    try {
      const cloud = await import('./cloud-app.mjs');
      await cloud.bootCloud();
    } catch (error) {
      const main = el('main');
      if (main) {
        const message = document.createElement('p');
        message.className = 'error';
        message.setAttribute('role', 'alert');
        message.textContent = (lang === 'zh' ? '云模式加载失败：' : 'Cloud mode failed: ')
          + (error && error.message ? error.message : String(error));
        main.insertBefore(message, main.firstChild);
      }
    }
  }

  async function boot() {
    applyI18n();
    if (isCloudMode()) { await bootCloudMode(); return; }
    const pairParam = new URLSearchParams(window.location.search).get('pair');
    if (pairParam) { el('pair-code').value = pairParam; }
    el('pair-button').addEventListener('click', pair);
    el('start-workout').addEventListener('click', startWorkout);
    el('resume-workout').addEventListener('click', () => showScreen('workout'));
    el('finish-workout').addEventListener('click', finishWorkout);
    el('discard-workout').addEventListener('click', async () => {
      if (!currentDraft || !window.confirm(t('workout.discard.confirm'))) return;
      await idbTx(['drafts'], 'readwrite', (tx) => tx.objectStore('drafts').delete(currentDraft.id));
      currentDraft = null; showScreen('today');
    });
    el('sync-now').addEventListener('click', () => syncOutbox(true));
    document.querySelectorAll('.bottomnav button').forEach((button) => {
      button.addEventListener('click', () => showScreen(button.dataset.screen));
    });
    const updateNet = () => {
      const online = navigator.onLine;
      el('net-status').textContent = online ? (token() ? 'online' : 'local') : 'offline';
      el('net-status').classList.toggle('online', online && !!token());
    };
    window.addEventListener('online', () => { updateNet(); syncOutbox(false); });
    window.addEventListener('offline', updateNet);
    updateNet();
    await restoreDraft();
    if (!token()) showScreen('pair'); else showScreen('today');
    syncOutbox(false);
    setInterval(() => syncOutbox(false), 30000);
    if ('serviceWorker' in navigator) navigator.serviceWorker.register('sw.js').catch(() => {});
  }
  document.addEventListener('DOMContentLoaded', boot);
})();
