/**
 * Production FA tool declarations exposed to the Pi model.
 *
 * Every tool call is forwarded to Java (PI_SIDECAR_TOOL_EXEC=proxy) where AgentPolicy/
 * ToolRegistry performs independent authorization and schema validation. This module never
 * touches SQL, the filesystem, shell, HTTP or the user database.
 */

import { Type } from "typebox";
import { defineTool, type ToolDefinition } from "@earendil-works/pi-coding-agent";
import type { JsonObject, ToolName } from "./protocol.js";

const planName = Type.Optional(Type.String({ maxLength: 200, description: "Target training plan name (optional)." }));
const date = Type.Optional(Type.String({ pattern: "^[0-9]{4}-[0-9]{2}-[0-9]{2}$", description: "ISO date YYYY-MM-DD." }));

const todayParameters = Type.Object({
  date,
  planName,
}, { additionalProperties: false });

const analysisParameters = Type.Object({
  exerciseName: Type.String({ minLength: 1, maxLength: 200, description: "Exercise name to query." }),
  windowDays: Type.Optional(Type.Integer({ minimum: 7, maximum: 365 })),
  metric: Type.Optional(Type.String({ enum: ["E1RM", "REPS_AT_LOAD", "WORK_SETS"], maxLength: 64 })),
  planName,
}, { additionalProperties: false });

const weeklyParameters = Type.Object({
  basis: Type.Optional(Type.String({ enum: ["NATURAL_WEEK", "ROLLING_7D"] })),
  referenceDate: Type.Optional(Type.String({ pattern: "^[0-9]{4}-[0-9]{2}-[0-9]{2}$" })),
  planName,
}, { additionalProperties: false });

const nutritionParameters = Type.Object({
  asOfDate: Type.Optional(Type.String({ pattern: "^[0-9]{4}-[0-9]{2}-[0-9]{2}$" })),
}, { additionalProperties: false });

const trainingHistoryParameters = Type.Object({
  planName,
  from: date,
  to: date,
  limit: Type.Optional(Type.Integer({ minimum: 1, maximum: 50 })),
}, { additionalProperties: false });

const muscleVolumeParameters = Type.Object({
  planName,
  windowDays: Type.Optional(Type.Integer({ minimum: 7, maximum: 365 })),
  asOfDate: date,
}, { additionalProperties: false });

const rangeParameters = Type.Object({ from: date, to: date }, { additionalProperties: false });

const scheduleParameters = Type.Object({ planName, from: date, to: date },
  { additionalProperties: false });

const memoryParameters = Type.Object({
  query: Type.Optional(Type.String({ maxLength: 100 })),
  category: Type.Optional(Type.String({ enum: ["PROFILE", "GOAL", "PREFERENCE", "EPISODIC", "SEMANTIC", "PROCEDURAL", "DECISION"] })),
  limit: Type.Optional(Type.Integer({ minimum: 1, maximum: 20 })),
}, { additionalProperties: false });

const runSkillParameters = Type.Object({
  skillId: Type.String({ maxLength: 40 }),
  payload: Type.Optional(Type.Object({}, { additionalProperties: true })),
}, { additionalProperties: false });

const proposeParameters = Type.Object({
  workoutUuid: Type.String({ minLength: 1, maxLength: 128 }),
  exerciseName: Type.String({ minLength: 1, maxLength: 200 }),
  fromWeightKg: Type.Number(),
  toWeightKg: Type.Number(),
  expectedRevision: Type.Integer({ minimum: 1 }),
  recommendationId: Type.Optional(Type.String({ maxLength: 128 })),
}, { additionalProperties: false });

export type ToolBridge = (toolCallId: string, toolName: ToolName, args: JsonObject) => Promise<unknown>;

function toJsonText(data: unknown): string {
  return JSON.stringify(data);
}

function tool(
  name: ToolName,
  label: string,
  description: string,
  parameters: ReturnType<typeof Type.Object>,
  bridge: ToolBridge,
): ToolDefinition {
  return defineTool({
    name,
    label,
    description,
    parameters,
    execute: async (toolCallId: string, params: unknown) => {
      const args = params as JsonObject;
      const data = await bridge(toolCallId, name, args);
      return { content: [{ type: "text" as const, text: toJsonText(data) }], details: { tool: name } };
    },
  });
}

export function createCustomTools(bridge: ToolBridge): ToolDefinition[] {
  return [
    tool("today_summary", "Today Summary", "Read-only summary of today's planned/completed training, diet and body weight. No side effects.", todayParameters, bridge),
    tool("analysis_query", "Analysis Query", "Read-only analysis query for one exercise over a window. Returns points with source ids and completeness.", analysisParameters, bridge),
    tool("weekly_review", "Weekly Review", "Read-only structured weekly review. Missing data is reported as insufficient, never zero.", weeklyParameters, bridge),
    tool("nutrition_targets", "Nutrition Targets", "Read-only nutrition target estimate. Not medical advice.", nutritionParameters, bridge),
    tool("training_history", "Training History", "Read-only completed training history summary; missing data is not zero.", trainingHistoryParameters, bridge),
    tool("muscle_volume", "Muscle Volume", "Read-only working-set and volume summary by muscle group; no recovery/injury conclusion.", muscleVolumeParameters, bridge),
    tool("diet_summary", "Diet Summary", "Read-only daily calorie/macro summary with completeness flags.", rangeParameters, bridge),
    tool("body_metrics", "Body Metrics", "Read-only body weight/body-fat/waist records; missing values stay null.", rangeParameters, bridge),
    tool("schedule_query", "Schedule Query", "Read-only future schedule summary with state and revision.", scheduleParameters, bridge),
    tool("memory_search", "Memory Search", "Read-only structured long-term memory retrieval with source/confidence/time; conflicts need user confirmation.", memoryParameters, bridge),
    tool("profile_summary", "Fitness Profile", "Read-only user-provided fitness profile/goal summary; missing fields stay unknown.", Type.Object({}, { additionalProperties: false }), bridge),
    tool("run_skill", "Run Fitness Skill", "Run a versioned read-only Fitness Skill (training_planning/progressive_overload/nutrition_analysis/cycle_review).", runSkillParameters, bridge),
    tool("propose_schedule_weight_adjustment", "Propose Schedule Weight", "Create a pending proposal only; the user must confirm before any schedule write. Never writes directly.", proposeParameters, bridge),
  ];
}

/** Production sidecar does not execute tools locally (no database/fixtures in this module). */
export function runLocalTool(_toolName: ToolName, _args: JsonObject): never {
  throw new Error("LOCAL_TOOL_EXEC_DISABLED: production sidecar must proxy tools to Java");
}
