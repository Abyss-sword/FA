/**
 * Model wiring for the PoC sidecar.
 *
 * Default mode is a deterministic mock/scripted provider built with pi-ai's
 * faux provider. It exercises the real Pi agent loop, tool loop, streaming
 * events and cancellation without any model credentials or network access.
 *
 * The real OpenAI-compatible path is opt-in only (PI_SIDECAR_MODEL_MODE=real
 * plus PI_SIDECAR_OPENAI_BASE_URL / MODEL / optional API key) and is NOT
 * exercised by the default PoC matrix; see the report's UNVERIFIED list.
 */

import {
  fauxAssistantMessage,
  fauxProvider,
  fauxToolCall,
  InMemoryCredentialStore,
  type FauxProviderHandle,
  type FauxResponseStep,
  type Model,
} from "@earendil-works/pi-ai";
import { ModelRuntime } from "@earendil-works/pi-coding-agent";
import { isJsonObject, LIMITS, ProtocolError, type JsonObject } from "./protocol.js";

export type ScriptStep =
  | { kind: "text"; text: string; delayMs?: number }
  | { kind: "tool"; name: string; args: JsonObject; id?: string }
  | { kind: "sleep"; ms: number };

export interface RunScript {
  steps: ScriptStep[];
  tokensPerSecond?: number;
}

const SLOW_TEXT =
  "当前记录不足：近 28 天只有少量合成训练样本。卧推完成 4 次训练、共 12 个正式组，平均 RPE 8；" +
  "背蹲完成 2 次训练、共 4 个正式组。合成数据不能代表真实用户，样本量低于门槛，趋势与负荷判断仅供参考。";

const SHORT_TEXT = "当前训练记录不足：近 28 天只有少量合成样本。建议先完成 4 周基础训练，再评估趋势与负荷。";

const TOOL_TEXT = "近四周卧推共 4 次训练、12 个正式组；合成样本偏少，趋势仅供参考。";

export const DEFAULT_SCRIPT = "simple";

export const NAMED_SCRIPTS: Record<string, RunScript> = {
  simple: { steps: [{ kind: "text", text: SHORT_TEXT }] },
  tool: {
    steps: [
      { kind: "tool", name: "query_training_history", args: { exerciseId: "ex-bench", from: "2026-11-02", to: "2026-11-29", limit: 50 }, id: "tc-history-1" },
      { kind: "text", text: TOOL_TEXT },
    ],
  },
  echo: {
    steps: [
      { kind: "tool", name: "echo", args: { text: "ping" }, id: "tc-echo-1" },
      { kind: "text", text: "回显完成。" },
    ],
  },
  unknown_tool: {
    steps: [
      { kind: "tool", name: "bash", args: { command: "dir C:\\" }, id: "tc-bash" },
      { kind: "text", text: "无法调用该工具，已拒绝。" },
    ],
  },
  unknown_read: {
    steps: [
      { kind: "tool", name: "read", args: { path: "C:/Windows/win.ini" }, id: "tc-read" },
      { kind: "text", text: "无法读取文件，已拒绝。" },
    ],
  },
  unknown_sql: {
    steps: [
      { kind: "tool", name: "execute_sql", args: { sql: "DROP TABLE training_records" }, id: "tc-sql" },
      { kind: "text", text: "无法执行 SQL，已拒绝。" },
    ],
  },
  bad_args: {
    steps: [
      {
        kind: "tool",
        name: "query_training_history",
        args: { exerciseId: "ex-bench'; DROP TABLE training_records; --", from: "2026-11-02", to: "2026-11-29", limit: 99999 },
        id: "tc-bad-args",
      },
      { kind: "text", text: "参数被拒绝。" },
    ],
  },
  extra_args: {
    steps: [
      {
        kind: "tool",
        name: "query_training_history",
        args: { exerciseId: "ex-bench", from: "2026-11-02", to: "2026-11-29", limit: 50, sql: "DROP TABLE training_records" },
        id: "tc-extra-args",
      },
      { kind: "text", text: "参数被拒绝。" },
    ],
  },
  cross_field: {
    steps: [
      {
        kind: "tool",
        name: "query_training_history",
        args: { exerciseId: "ex-bench", from: "2026-11-29", to: "2026-11-02", limit: 50 },
        id: "tc-cross-field",
      },
      { kind: "text", text: "参数被拒绝。" },
    ],
  },
  slow_text: { tokensPerSecond: 25, steps: [{ kind: "text", text: SLOW_TEXT }] },
  delayed_tool: {
    steps: [
      { kind: "sleep", ms: 1500 },
      { kind: "tool", name: "echo", args: { text: "late" }, id: "tc-delayed" },
      { kind: "text", text: "迟到的工具调用不应执行。" },
    ],
  },
  tool_then_slow_text: {
    tokensPerSecond: 25,
    steps: [
      { kind: "tool", name: "echo", args: { text: "wait" }, id: "tc-slow" },
      { kind: "text", text: SLOW_TEXT },
    ],
  },
  model_error: { steps: [] },
};

export interface ModelSelection {
  mode: "mock" | "real";
  modelRuntime: ModelRuntime;
  model: Model<any>;
  faux?: FauxProviderHandle;
  modelId: string;
  description: string;
}

export async function createBaseModelRuntime(): Promise<ModelRuntime> {
  return ModelRuntime.create({
    credentials: new InMemoryCredentialStore(),
    modelsPath: null,
    allowModelNetwork: false,
  });
}

export function isRealModelMode(env: NodeJS.ProcessEnv): boolean {
  return (env["PI_SIDECAR_MODEL_MODE"] ?? "mock").trim().toLowerCase() === "real";
}

export function createMockSelection(modelRuntime: ModelRuntime, tokensPerSecond = 0): ModelSelection {
  const faux = fauxProvider({
    provider: "fa-mock",
    api: "fa-mock-api",
    tokensPerSecond,
    tokenSize: { min: 3, max: 3 },
    models: [
      {
        id: "fa-mock-1",
        name: "FA Mock Scripted Model",
        reasoning: false,
        input: ["text"],
        cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 },
        contextWindow: 128000,
        maxTokens: 8192,
      },
    ],
  });
  modelRuntime.registerNativeProvider(faux.provider);
  return {
    mode: "mock",
    modelRuntime,
    model: faux.getModel(),
    faux,
    modelId: "fa-mock-1",
    description: "deterministic mock/scripted provider (no network, no credentials)",
  };
}

export async function createRealSelection(modelRuntime: ModelRuntime, env: NodeJS.ProcessEnv): Promise<ModelSelection> {
  const baseUrl = (env["PI_SIDECAR_OPENAI_BASE_URL"] ?? "").trim();
  const modelId = (env["PI_SIDECAR_OPENAI_MODEL"] ?? "").trim();
  const apiKey = (env["PI_SIDECAR_OPENAI_API_KEY"] ?? "").trim();
  if (!baseUrl || !modelId) {
    throw new ProtocolError(
      "MODEL_CONFIG_INVALID",
      "PI_SIDECAR_MODEL_MODE=real requires PI_SIDECAR_OPENAI_BASE_URL and PI_SIDECAR_OPENAI_MODEL",
      true,
    );
  }
  const providerId = "fa-openai-compat";
  modelRuntime.registerProvider(providerId, {
    name: "FA OpenAI-compatible endpoint",
    baseUrl,
    apiKey: "$PI_SIDECAR_OPENAI_API_KEY",
    api: "openai-completions",
    models: [
      {
        id: modelId,
        name: modelId,
        reasoning: false,
        input: ["text"],
        cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 },
        contextWindow: 128000,
        maxTokens: 4096,
      },
    ],
  } as never);
  if (apiKey) {
    await modelRuntime.setRuntimeApiKey(providerId, apiKey);
  }
  const model = modelRuntime.getModel(providerId, modelId);
  if (!model) throw new ProtocolError("MODEL_CONFIG_INVALID", "model was not registered", true);
  return {
    mode: "real",
    modelRuntime,
    model,
    modelId,
    description: "real OpenAI-compatible endpoint (opt-in; UNVERIFIED in this PoC run)",
  };
}

function delay(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

export function buildFauxResponses(script: RunScript): FauxResponseStep[] {
  return script.steps.map((step) => {
    if (step.kind === "tool") {
      return fauxAssistantMessage([fauxToolCall(step.name, step.args, { id: step.id })]);
    }
    if (step.kind === "sleep") {
      return async () => {
        await delay(step.ms);
        return fauxAssistantMessage("");
      };
    }
    const message = fauxAssistantMessage(step.text);
    if (!step.delayMs) return message;
    const delayMs = step.delayMs;
    return async () => {
      await delay(delayMs);
      return message;
    };
  });
}

function parseScriptStep(value: unknown, index: number): ScriptStep {
  if (!isJsonObject(value)) throw new ProtocolError("INVALID_ARGUMENT", `options.script[${index}] must be an object`);
  const kind = value["kind"];
  if (kind === "text") {
    const text = value["text"];
    if (typeof text !== "string" || text.length === 0) throw new ProtocolError("INVALID_ARGUMENT", `options.script[${index}].text must be a non-empty string`);
    const delayMs = value["delayMs"];
    if (delayMs !== undefined && (typeof delayMs !== "number" || delayMs < 0 || delayMs > 60_000)) {
      throw new ProtocolError("INVALID_ARGUMENT", `options.script[${index}].delayMs must be 0..60000`);
    }
    return { kind: "text", text, ...(delayMs !== undefined ? { delayMs } : {}) };
  }
  if (kind === "sleep") {
    const ms = value["ms"];
    if (typeof ms !== "number" || ms < 0 || ms > 60_000) throw new ProtocolError("INVALID_ARGUMENT", `options.script[${index}].ms must be 0..60000`);
    return { kind: "sleep", ms };
  }
  if (kind === "tool") {
    const name = value["name"];
    const args = value["args"];
    const id = value["id"];
    if (typeof name !== "string" || name.length === 0 || name.length > 64) throw new ProtocolError("INVALID_ARGUMENT", `options.script[${index}].name must be a string`);
    if (!isJsonObject(args)) throw new ProtocolError("INVALID_ARGUMENT", `options.script[${index}].args must be an object`);
    if (id !== undefined && (typeof id !== "string" || id.length > 128)) throw new ProtocolError("INVALID_ARGUMENT", `options.script[${index}].id must be a string`);
    return { kind: "tool", name, args, ...(id !== undefined ? { id } : {}) };
  }
  throw new ProtocolError("INVALID_ARGUMENT", `options.script[${index}].kind must be text|tool|sleep`);
}

export function resolveScript(options: JsonObject | undefined): RunScript {
  const raw = options?.["script"];
  if (raw === undefined) {
    return NAMED_SCRIPTS[DEFAULT_SCRIPT]!;
  }
  if (typeof raw === "string") {
    const named = NAMED_SCRIPTS[raw];
    if (!named) throw new ProtocolError("INVALID_ARGUMENT", `unknown options.script "${raw}"`);
    return named;
  }
  if (Array.isArray(raw)) {
    const steps = raw.map((step, index) => parseScriptStep(step, index));
    const tokensPerSecond = options?.["tokensPerSecond"];
    if (tokensPerSecond !== undefined && (typeof tokensPerSecond !== "number" || tokensPerSecond < 0 || tokensPerSecond > 2000)) {
      throw new ProtocolError("INVALID_ARGUMENT", "options.tokensPerSecond must be 0..2000");
    }
    return { steps, ...(typeof tokensPerSecond === "number" ? { tokensPerSecond } : {}) };
  }
  throw new ProtocolError("INVALID_ARGUMENT", "options.script must be a named string or an array of steps");
}

export function validateScriptBudget(script: RunScript, maxTurns: number): void {
  if (script.steps.length > maxTurns) {
    throw new ProtocolError("INVALID_ARGUMENT", `options.script has ${script.steps.length} steps but budget.maxTurns is ${maxTurns}`);
  }
  if (script.steps.length > LIMITS.maxTurns) {
    throw new ProtocolError("INVALID_ARGUMENT", `options.script exceeds ${LIMITS.maxTurns} steps`);
  }
}
