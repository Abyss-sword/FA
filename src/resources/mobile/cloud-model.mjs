/* FitnessAnalyzer 3.5-B Lite PWA 云模式纯模型：SCHEDULE -> 草稿 -> SESSION 明文。
 * 无 DOM / 无 IndexedDB 依赖，浏览器与 Node 测试共用；加解密在 sync-core.mjs，存储事务在 sync-store.mjs。 */
import { SESSION_FORMAT, SCHEDULE_FORMAT, SyncCoreError } from './sync-core.mjs';

export function localDateText(date = new Date()) {
  const year = date.getFullYear();
  const month = String(date.getMonth() + 1).padStart(2, '0');
  const day = String(date.getDate()).padStart(2, '0');
  return year + '-' + month + '-' + day;
}

export function addDaysLocal(dateText, days) {
  const parts = String(dateText).split('-').map(Number);
  const local = new Date(parts[0], parts[1] - 1, parts[2]);
  local.setDate(local.getDate() + days);
  return localDateText(local);
}

function newId() {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') return crypto.randomUUID();
  throw new SyncCoreError('RANDOM_UNAVAILABLE', 'crypto.randomUUID 不可用');
}

function assertSchedule(schedule) {
  if (!schedule || typeof schedule !== 'object') throw new SyncCoreError('INVALID_SCHEDULE', '日程为空');
  if (schedule.format && schedule.format !== SCHEDULE_FORMAT) throw new SyncCoreError('INVALID_SCHEDULE', '日程格式不匹配');
  if (typeof schedule.workoutId !== 'string' || !schedule.workoutId) throw new SyncCoreError('INVALID_SCHEDULE', '日程缺少 workoutId');
  if (!Array.isArray(schedule.exercises)) throw new SyncCoreError('INVALID_SCHEDULE', '日程缺少 exercises');
}

/** 把桌面发布的 SCHEDULE 明文转成 PWA 训练草稿（只读，不修改日程）。 */
export function scheduleToDraft(schedule, options = {}) {
  assertSchedule(schedule);
  const makeId = options.newId || newId;
  const draft = {
    id: 'draft-' + makeId(),
    clientId: makeId(),
    date: schedule.scheduledDate || options.date || localDateText(),
    workoutId: schedule.workoutId,
    planName: schedule.planName == null ? null : String(schedule.planName),
    planVersionId: schedule.planVersionId == null ? null : String(schedule.planVersionId),
    planRevision: schedule.revision == null ? null : Number(schedule.revision),
    scheduledDate: schedule.scheduledDate || null,
    name: schedule.name || schedule.planName || '训练',
    startedAt: options.startedAt || new Date().toISOString(),
    source: 'SCHEDULE',
    exercises: schedule.exercises.map((exercise) => {
      if (!exercise || typeof exercise !== 'object') throw new SyncCoreError('INVALID_SCHEDULE', '日程动作不合法');
      const sets = Array.isArray(exercise.sets) ? exercise.sets : [];
      return {
        exerciseId: Number(exercise.exerciseId),
        name: exercise.name == null ? '' : String(exercise.name),
        lastPerformance: null,
        sets: sets.map((set, setIndex) => ({
          setIndex: set && set.setIndex != null ? Number(set.setIndex) : setIndex,
          weightKg: set && set.weightKg != null ? Number(set.weightKg) : 0,
          reps: set && set.reps != null ? Math.max(0, Math.round(Number(set.reps))) : 0,
          done: false,
          setUuid: makeId(),
          clientId: makeId(),
          revision: 1,
          completedAt: null,
          restSeconds: set && set.restSeconds != null ? Number(set.restSeconds) : null,
          warmup: !!(set && set.warmup),
          rpe: null, rir: null, failed: false
        }))
      };
    })
  };
  return draft;
}

/** 草稿中已完成且次数有效的组，转成 SESSION 组级证据；不修改草稿。 */
export function completedSetsOf(exercise) {
  const sets = Array.isArray(exercise && exercise.sets) ? exercise.sets : [];
  return sets.filter((set) => set && set.done && Math.round(Number(set.reps) || 0) !== 0);
}

/**
 * 草稿 -> SESSION 明文（契约 §3.3 字段）。只保留已完成且次数 > 0 的组；
 * sessionUuid/clientId/deviceId 由调用方提供（PWA 首次保存时生成并持久化）。
 */
export function draftToSession(draft, options = {}) {
  if (!draft || typeof draft !== 'object') throw new SyncCoreError('INVALID_SESSION', '训练草稿为空');
  const exercises = Array.isArray(draft.exercises) ? draft.exercises : [];
  const mapped = exercises.map((exercise) => ({
    exerciseId: Number(exercise.exerciseId),
    name: exercise.name == null ? '' : String(exercise.name),
    sets: completedSetsOf(exercise).map((set) => ({
      setUuid: String(set.setUuid || (options.newId || newId)()),
      clientId: String(set.clientId || set.setUuid || (options.newId || newId)()),
      revision: Math.max(1, Math.round(Number(set.revision) || 1)),
      weightKg: Number(set.weightKg) || 0,
      reps: Math.max(0, Math.round(Number(set.reps) || 0)),
      completed: true,
      completedAt: set.completedAt || options.endedAt || new Date().toISOString(),
      rpe: set.rpe == null ? null : Number(set.rpe),
      rir: set.rir == null ? null : Number(set.rir),
      warmup: !!set.warmup,
      failed: !!set.failed,
      restSeconds: set.restSeconds == null ? null : Math.round(Number(set.restSeconds))
    }))
  })).filter((exercise) => exercise.sets.length > 0);
  if (!mapped.length) throw new SyncCoreError('INVALID_SESSION', '至少完成一组才能保存训练');
  const sessionUuid = options.sessionUuid || newId();
  const startedAt = draft.startedAt || options.startedAt || new Date().toISOString();
  const endedAt = options.endedAt || new Date().toISOString();
  return {
    format: SESSION_FORMAT,
    sessionUuid,
    clientId: options.clientId || sessionUuid,
    sessionDate: draft.date || localDateText(),
    planName: draft.planName == null ? null : String(draft.planName),
    workoutUuid: draft.workoutId == null ? null : String(draft.workoutId),
    sourcePlannedDate: draft.scheduledDate == null ? (draft.date || localDateText()) : String(draft.scheduledDate),
    prescriptionRevision: draft.planRevision == null ? null : Number(draft.planRevision),
    title: String(draft.name || draft.planName || '训练'),
    startedAt,
    endedAt,
    zoneId: options.zoneId || (Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC'),
    deviceId: options.deviceId || null,
    createdAt: options.createdAt || endedAt,
    exercises: mapped
  };
}

/** 今日可选日程：未删除、scheduledDate 命中；同 workoutId 取最大 revision。 */
export function collectSchedulesForDate(rows, date) {
  const list = (Array.isArray(rows) ? rows : []).filter((row) => {
    return row && row.schedule && !row.deleted && row.schedule.scheduledDate === date;
  });
  const byWorkout = new Map();
  for (const row of list) {
    const key = row.schedule.workoutId || row.workoutId;
    const previous = byWorkout.get(key);
    if (!previous || Number(row.revision) > Number(previous.revision)) byWorkout.set(key, row);
  }
  return Array.from(byWorkout.values()).sort((left, right) => String(left.schedule.name || '').localeCompare(String(right.schedule.name || '')));
}
