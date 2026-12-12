/**
 * The only two tools exposed by the PoC sidecar.
 *
 * Parameter schemas are strict (no additional properties); Pi validates model
 * tool arguments against these schemas before execute() is called. Semantic
 * cross-field checks run inside execute() and throw so the model receives a
 * tool error. Nothing here performs I/O, SQL, shell or network access.
 */

import { Type } from "typebox";
import { defineTool, type ToolDefinition } from "@earendil-works/pi-coding-agent";
import { localEcho, querySyntheticTrainingHistory, type HistoryQuery } from "./fixtures.js";
import type { JsonObject, ToolName } from "./protocol.js";

export const ECHO_TOOL: ToolName = "echo";
export const HISTORY_TOOL: ToolName = "query_training_history";

const DATE_PATTERN = "^[0-9]{4}-[0-9]{2}-[0-9]{2}$";

const echoParameters = Type.Object(
  {
    text: Type.String({ minLength: 1, maxLength: 2000, description: "Text to echo back (1..2000 chars)." }),
  },
  { additionalProperties: false },
);

const historyParameters = Type.Object(
  {
    exerciseId: Type.Optional(Type.String({
      minLength: 1,
      maxLength: 64,
      pattern: "^[a-z0-9-]+$",
      description: "Synthetic exercise id such as ex-bench or ex-squat.",
    })),
    from: Type.String({ pattern: DATE_PATTERN, description: "Inclusive ISO start date (YYYY-MM-DD)." }),
    to: Type.String({ pattern: DATE_PATTERN, description: "Inclusive ISO end date (YYYY-MM-DD)." }),
    cursor: Type.Optional(Type.String({ maxLength: 128, description: "Opaque pagination cursor." })),
    limit: Type.Optional(Type.Integer({ minimum: 1, maximum: 200, description: "Page size (default 50, max 200)." })),
  },
  { additionalProperties: false },
);

export type ToolBridge = (toolCallId: string, toolName: ToolName, args: JsonObject) => Promise<unknown>;

function toJsonText(data: unknown): string {
  return JSON.stringify(data);
}

export function createCustomTools(bridge: ToolBridge): ToolDefinition[] {
  return [
    defineTool({
      name: ECHO_TOOL,
      label: "Echo",
      description: "Echo the input text back. Deterministic PoC tool with no side effects and no I/O.",
      parameters: echoParameters,
      execute: async (toolCallId, params) => {
        const args = params as JsonObject;
        const data = await bridge(toolCallId, ECHO_TOOL, args);
        return { content: [{ type: "text" as const, text: toJsonText(data) }], details: { tool: ECHO_TOOL } };
      },
    }),
    defineTool({
      name: HISTORY_TOOL,
      label: "Query Training History",
      description: "Query deterministic synthetic training-history fixtures. No database, no real user data, no SQL.",
      parameters: historyParameters,
      execute: async (toolCallId, params) => {
        const args = params as JsonObject;
        const from = String(args["from"] ?? "");
        const to = String(args["to"] ?? "");
        if (from > to) {
          throw new Error("INVALID_ARGUMENT: from must be on or before to");
        }
        const data = await bridge(toolCallId, HISTORY_TOOL, args);
        return { content: [{ type: "text" as const, text: toJsonText(data) }], details: { tool: HISTORY_TOOL } };
      },
    }),
  ];
}

/** Local deterministic execution used only by PI_SIDECAR_TOOL_EXEC=local self-tests. */
export function runLocalTool(toolName: ToolName, args: JsonObject): JsonObject {
  if (toolName === ECHO_TOOL) {
    return localEcho(String(args["text"] ?? ""));
  }
  return querySyntheticTrainingHistory(args as unknown as HistoryQuery);
}
