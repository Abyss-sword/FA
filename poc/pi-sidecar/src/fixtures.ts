/**
 * Deterministic synthetic training-history fixtures for the PoC.
 *
 * No database, no file I/O, no network, no real user data. The same constants
 * back the standalone sidecar self-test; the Java probe keeps an independent
 * copy so the tool-result path can be exercised cross-process.
 */

import type { JsonObject } from "./protocol.js";

export const FIXTURE_AS_OF = "2026-11-29";
export const FIXTURE_ALGORITHM_VERSION = "poc-fixture-v1";

export interface SyntheticTrainingSet {
  weightKg: number;
  reps: number;
  rpe: number;
}

export interface SyntheticTrainingSession {
  sessionId: string;
  exerciseId: string;
  exerciseName: string;
  date: string;
  sets: SyntheticTrainingSet[];
  sourceRef: string;
}

export const SYNTHETIC_TRAINING_HISTORY: readonly SyntheticTrainingSession[] = Object.freeze([
  { sessionId: "syn-sess-1001", exerciseId: "ex-bench", exerciseName: "Barbell Bench Press", date: "2026-11-02", sets: [{ weightKg: 60, reps: 8, rpe: 7 }, { weightKg: 60, reps: 8, rpe: 8 }, { weightKg: 60, reps: 7, rpe: 9 }], sourceRef: "fixture:bench:2026-11-02" },
  { sessionId: "syn-sess-1002", exerciseId: "ex-bench", exerciseName: "Barbell Bench Press", date: "2026-11-09", sets: [{ weightKg: 62.5, reps: 8, rpe: 7 }, { weightKg: 62.5, reps: 8, rpe: 8 }, { weightKg: 62.5, reps: 8, rpe: 8 }], sourceRef: "fixture:bench:2026-11-09" },
  { sessionId: "syn-sess-1003", exerciseId: "ex-bench", exerciseName: "Barbell Bench Press", date: "2026-11-16", sets: [{ weightKg: 62.5, reps: 8, rpe: 8 }, { weightKg: 65, reps: 6, rpe: 8 }, { weightKg: 65, reps: 6, rpe: 9 }], sourceRef: "fixture:bench:2026-11-16" },
  { sessionId: "syn-sess-1004", exerciseId: "ex-bench", exerciseName: "Barbell Bench Press", date: "2026-11-24", sets: [{ weightKg: 65, reps: 7, rpe: 8 }, { weightKg: 65, reps: 7, rpe: 8 }, { weightKg: 65, reps: 6, rpe: 9 }], sourceRef: "fixture:bench:2026-11-24" },
  { sessionId: "syn-sess-2001", exerciseId: "ex-squat", exerciseName: "Back Squat", date: "2026-11-06", sets: [{ weightKg: 80, reps: 6, rpe: 7 }, { weightKg: 80, reps: 6, rpe: 8 }], sourceRef: "fixture:squat:2026-11-06" },
  { sessionId: "syn-sess-2002", exerciseId: "ex-squat", exerciseName: "Back Squat", date: "2026-11-20", sets: [{ weightKg: 82.5, reps: 6, rpe: 8 }, { weightKg: 82.5, reps: 6, rpe: 8 }], sourceRef: "fixture:squat:2026-11-20" },
]);

export interface HistoryQuery {
  exerciseId?: string;
  from: string;
  to: string;
  cursor?: string;
  limit?: number;
}

export function querySyntheticTrainingHistory(query: HistoryQuery): JsonObject {
  const limit = query.limit ?? 50;
  const matched = SYNTHETIC_TRAINING_HISTORY
    .filter((session) => (query.exerciseId ? session.exerciseId === query.exerciseId : true))
    .filter((session) => session.date >= query.from && session.date <= query.to)
    .slice()
    .sort((a, b) => (a.date === b.date ? a.sessionId.localeCompare(b.sessionId) : a.date.localeCompare(b.date)));
  const page = matched.slice(0, limit);
  const dataQuality = matched.length >= 2 ? "OK" : "INSUFFICIENT_DATA";
  return {
    items: page.map((session) => ({
      sessionId: session.sessionId,
      exerciseId: session.exerciseId,
      exerciseName: session.exerciseName,
      date: session.date,
      sets: session.sets,
      sourceRef: session.sourceRef,
    })),
    nextCursor: matched.length > limit ? `offset-${limit}` : null,
    dataQuality,
    sourceRefs: page.map((session) => session.sourceRef),
    asOf: FIXTURE_AS_OF,
    algorithmVersion: FIXTURE_ALGORITHM_VERSION,
    truncation: { truncated: matched.length > limit, limit, totalMatched: matched.length },
    synthetic: true,
  };
}

export function localEcho(text: string): JsonObject {
  return { echo: text, length: text.length, synthetic: true, source: "poc-local-deterministic" };
}
