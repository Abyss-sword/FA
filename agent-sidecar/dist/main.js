#!/usr/bin/env node
/**
 * FA Pi Agent sidecar (PoC) - JSONL v1 transport and lifecycle.
 *
 * Reads one JSON object per line from stdin, writes protocol JSON lines to
 * stdout, sanitized logs/metrics to stderr. Single active run; unknown types
 * and versions are rejected explicitly; message size, tool calls and run
 * deadline are bounded.
 */
import { mkdirSync } from "node:fs";
import { isAbsolute, join, resolve } from "node:path";
import { createBaseModelRuntime, createMockSelection, createRealSelection, isRealModelMode, resolveScript, validateScriptBudget, } from "./provider.js";
import { RunSession, SYSTEM_PROMPT_SHA256 } from "./runtime.js";
import { SYSTEM_PROMPT } from "./runtime.js";
import { isJsonObject, LIMITS, optionalInt, optionalObject, optionalString, PROTOCOL_VERSION, ProtocolError, requiredString, TOOL_NAMES, truncate, utf8Bytes, } from "./protocol.js";
const PI_VERSION = "0.83.0";
const KNOWN_INBOUND = new Set(["hello", "run.start", "run.cancel", "tool.result", "tool.progress", "ping", "shutdown"]);
let phase = "awaiting_hello";
let modelRuntime;
const realModelMode = isRealModelMode(process.env);
let realSelection;
let activeRun;
const seenRunIds = new Set();
let workdir = process.cwd();
let agentDir = process.cwd();
let toolExecMode = "proxy";
let heartbeatTimer;
let handshakeTimer;
function writeMessage(message) {
    process.stdout.write(JSON.stringify(message) + "\n");
}
function log(level, message, fields = {}) {
    process.stderr.write(JSON.stringify({ level, msg: message, ts: Date.now(), ...fields }) + "\n");
}
function metric(name, fields = {}) {
    process.stderr.write(JSON.stringify({ metric: name, ts: Date.now(), ...fields }) + "\n");
}
function protocolError(code, message, options = {}) {
    writeMessage({
        v: PROTOCOL_VERSION,
        type: "error",
        ...(options.id ? { id: options.id } : {}),
        ...(options.runId ? { runId: options.runId } : {}),
        code,
        message: truncate(message, 500),
        fatal: options.fatal === true,
    });
}
function shutdown(exitCode) {
    phase = "closing";
    if (heartbeatTimer)
        clearInterval(heartbeatTimer);
    if (handshakeTimer)
        clearTimeout(handshakeTimer);
    if (activeRun)
        activeRun.cancel("SIDECAR_SHUTDOWN");
    setTimeout(() => {
        process.exit(exitCode);
    }, 60);
}
function hooks() {
    return {
        workdir,
        agentDir,
        toolExecMode,
        faultUnsafeArgs: process.env["PI_SIDECAR_FAULT_UNSAFE_ARGS"] === "1",
        send: writeMessage,
        log,
        metric,
        onTerminal: (run) => {
            if (activeRun === run)
                activeRun = undefined;
        },
    };
}
function buildReady(helloId) {
    const memory = process.memoryUsage();
    return {
        v: PROTOCOL_VERSION,
        type: "ready",
        ...(helloId ? { id: helloId } : {}),
        protocolVersion: PROTOCOL_VERSION,
        runtime: {
            name: "@earendil-works/pi-coding-agent",
            version: PI_VERSION,
            adapter: "fa-pi-agent-sidecar",
            node: process.versions.node,
            pid: process.pid,
            platform: process.platform,
            arch: process.arch,
        },
        capabilities: {
            streaming: true,
            tools: [...TOOL_NAMES],
            cancel: true,
            heartbeat: true,
            usage: true,
            proposals: false,
            vision: false,
            sessionPersistence: "in-memory",
            model: {
                mode: realSelection ? "real" : "mock",
                modelId: realSelection ? realSelection.modelId : "fa-mock-1",
                realModelEnabled: Boolean(realSelection),
                description: realSelection ? realSelection.description : "deterministic mock/scripted provider (no network, no credentials)",
            },
            systemPrompt: {
                sha256: SYSTEM_PROMPT_SHA256,
                bytes: utf8Bytes(SYSTEM_PROMPT),
                preview: SYSTEM_PROMPT.slice(0, 160),
                overriddenFromPiDefault: true,
            },
            toolExecMode,
            faultInjection: {
                lateToolCall: process.env["PI_SIDECAR_FAULT_LATE_TOOL_CALL"] === "1",
                unsafeArgs: process.env["PI_SIDECAR_FAULT_UNSAFE_ARGS"] === "1",
            },
        },
        isolation: {
            cwd: workdir,
            agentDir,
            home: process.env["HOME"] ?? null,
            userProfile: process.env["USERPROFILE"] ?? null,
            envKeys: Object.keys(process.env).sort(),
            loadsUserPiConfig: false,
            loadsExtensions: false,
            loadsSkills: false,
            loadsMcp: false,
            builtinToolsEnabled: false,
            shellFileSqlTools: [],
        },
        limits: { ...LIMITS, toolNames: [...TOOL_NAMES] },
        memory: {
            rssBytes: memory.rss,
            heapTotalBytes: memory.heapTotal,
            heapUsedBytes: memory.heapUsed,
            externalBytes: memory.external,
        },
    };
}
function handleHello(message) {
    const id = typeof message["id"] === "string" ? message["id"] : undefined;
    if (phase !== "awaiting_hello") {
        protocolError("ALREADY_READY", "hello already completed", { id });
        return;
    }
    const clientProtocol = message["protocolVersion"] ?? message["v"];
    if (clientProtocol !== PROTOCOL_VERSION) {
        protocolError("PROTOCOL_VERSION_UNSUPPORTED", "client protocolVersion " + String(clientProtocol) + " is not supported (server=" + PROTOCOL_VERSION + ")", { id, fatal: true });
        log("error", "handshake rejected: protocol version mismatch", { clientProtocol });
        shutdown(1);
        return;
    }
    if (handshakeTimer)
        clearTimeout(handshakeTimer);
    phase = "ready";
    writeMessage(buildReady(id));
    log("info", "handshake complete", { protocolVersion: PROTOCOL_VERSION });
}
function parseRunRequest(message) {
    const id = requiredString(message, "id", 128);
    const runId = requiredString(message, "runId", 128);
    if (!/^[A-Za-z0-9._-]{1,128}$/.test(runId)) {
        throw new ProtocolError("INVALID_ARGUMENT", "runId must match [A-Za-z0-9._-]{1,128}");
    }
    if (seenRunIds.has(runId)) {
        throw new ProtocolError("DUPLICATE_RUN_ID", "runId " + runId + " was already used");
    }
    const userText = requiredString(message, "userText", LIMITS.maxUserTextBytes);
    const sessionId = optionalString(message, "sessionId", 128);
    const budgetObject = optionalObject(message, "budget") ?? {};
    const budget = {
        maxToolCalls: optionalInt(budgetObject, "maxToolCalls", 1, LIMITS.maxToolCalls) ?? LIMITS.defaultToolCalls,
        maxTurns: optionalInt(budgetObject, "maxTurns", 1, LIMITS.maxTurns) ?? LIMITS.defaultTurns,
        deadlineMs: optionalInt(budgetObject, "deadlineMs", 100, LIMITS.maxDeadlineMs) ?? LIMITS.defaultDeadlineMs,
        toolResultTimeoutMs: optionalInt(budgetObject, "toolResultTimeoutMs", 100, 60_000) ?? LIMITS.toolResultTimeoutMs,
    };
    const options = optionalObject(message, "options");
    const script = resolveScript(options);
    validateScriptBudget(script, budget.maxTurns);
    return {
        id,
        runId,
        userText,
        budget,
        script,
        ...(sessionId ? { sessionId } : {}),
    };
}
function handleRunStart(message) {
    const id = typeof message["id"] === "string" ? message["id"] : undefined;
    try {
        if (activeRun) {
            protocolError("RUN_ALREADY_ACTIVE", 'run "' + activeRun.runId + '" is still active (single-run policy)', { id, runId: activeRun.runId });
            return;
        }
        const request = parseRunRequest(message);
        const selection = realSelection ?? createMockSelection(modelRuntime, request.script.tokensPerSecond ?? 0);
        const run = new RunSession(request, selection, hooks());
        activeRun = run;
        seenRunIds.add(request.runId);
        log("info", "run.accepted", { id: request.id, runId: request.runId, modelMode: selection.mode });
        void run.start().catch((error) => {
            log("error", "run failed unexpectedly", {
                runId: request.runId,
                error: error instanceof Error ? error.message : String(error),
            });
            if (activeRun === run)
                activeRun = undefined;
        });
    }
    catch (error) {
        if (error instanceof ProtocolError) {
            protocolError(error.code, error.message, { id, fatal: error.fatal });
        }
        else {
            protocolError("INVALID_ARGUMENT", error instanceof Error ? error.message : String(error), { id });
        }
    }
}
function handleRunCancel(message) {
    const id = typeof message["id"] === "string" ? message["id"] : undefined;
    if (!activeRun) {
        protocolError("RUN_NOT_FOUND", "no active run to cancel", { id });
        return;
    }
    let runId;
    try {
        runId = requiredString(message, "runId", 128);
    }
    catch (error) {
        protocolError("INVALID_ARGUMENT", error instanceof Error ? error.message : String(error), { id });
        return;
    }
    if (runId !== activeRun.runId) {
        protocolError("RUN_NOT_FOUND", 'active run is "' + activeRun.runId + '"', { id, runId });
        return;
    }
    activeRun.cancel("CLIENT_CANCELLED");
}
function handleToolResult(message) {
    if (!activeRun) {
        protocolError("NO_ACTIVE_RUN", "tool.result received with no active run", {});
        return;
    }
    activeRun.onToolResult(message);
}
function handleLine(line) {
    let parsed;
    try {
        parsed = JSON.parse(line);
    }
    catch {
        protocolError("INVALID_JSON", "inbound line is not valid JSON (bytes=" + utf8Bytes(line) + ")");
        return;
    }
    if (!isJsonObject(parsed)) {
        protocolError("INVALID_JSON", "inbound message must be a JSON object");
        return;
    }
    const message = parsed;
    const type = message["type"];
    if (typeof type !== "string" || type.length === 0) {
        protocolError("UNKNOWN_TYPE", "message.type must be a non-empty string");
        return;
    }
    if (message["v"] !== PROTOCOL_VERSION) {
        const fatal = type === "hello";
        protocolError("VERSION_UNSUPPORTED", "unsupported message version " + String(message["v"]) + " (expected " + PROTOCOL_VERSION + ")", { fatal });
        if (fatal)
            shutdown(1);
        return;
    }
    if (!KNOWN_INBOUND.has(type)) {
        protocolError("UNKNOWN_TYPE", 'unsupported message type "' + type + '"');
        return;
    }
    if (phase === "closing")
        return;
    if (type === "hello") {
        handleHello(message);
        return;
    }
    if (phase !== "ready") {
        protocolError("NOT_READY", "hello handshake must complete before " + type);
        return;
    }
    switch (type) {
        case "run.start":
            handleRunStart(message);
            return;
        case "run.cancel":
            handleRunCancel(message);
            return;
        case "tool.result":
            handleToolResult(message);
            return;
        case "tool.progress":
            return;
        case "ping": {
            const id = typeof message["id"] === "string" ? message["id"] : undefined;
            writeMessage({ v: PROTOCOL_VERSION, type: "pong", ...(id ? { id } : {}) });
            return;
        }
        case "shutdown":
            log("info", "shutdown requested");
            shutdown(0);
            return;
        default:
            return;
    }
}
class LineReader {
    maxBytes;
    onLine;
    onOversize;
    buffer = "";
    discarding = false;
    constructor(maxBytes, onLine, onOversize) {
        this.maxBytes = maxBytes;
        this.onLine = onLine;
        this.onOversize = onOversize;
    }
    push(chunk) {
        this.buffer += chunk;
        let index = this.buffer.indexOf("\n");
        while (index >= 0) {
            let line = this.buffer.slice(0, index);
            this.buffer = this.buffer.slice(index + 1);
            if (line.endsWith("\r"))
                line = line.slice(0, -1);
            if (this.discarding) {
                this.discarding = false;
            }
            else if (line.trim() !== "") {
                if (utf8Bytes(line) > this.maxBytes) {
                    this.onOversize();
                }
                else {
                    this.onLine(line);
                }
            }
            index = this.buffer.indexOf("\n");
        }
        if (!this.discarding && utf8Bytes(this.buffer) > this.maxBytes) {
            this.discarding = true;
            this.buffer = "";
            this.onOversize();
        }
    }
}
async function boot() {
    const env = process.env;
    workdir = resolve(env["PI_SIDECAR_WORKDIR"] ?? process.cwd());
    agentDir = resolve(env["PI_SIDECAR_AGENT_DIR"] ?? join(workdir, "agent-home"));
    if (!isAbsolute(workdir) || !isAbsolute(agentDir))
        throw new Error("workdir/agentDir must be absolute");
    mkdirSync(workdir, { recursive: true });
    mkdirSync(agentDir, { recursive: true });
    toolExecMode = (env["PI_SIDECAR_TOOL_EXEC"] ?? "proxy").trim().toLowerCase() === "local" ? "local" : "proxy";
    modelRuntime = await createBaseModelRuntime(realModelMode);
    if (isRealModelMode(env)) {
        realSelection = await createRealSelection(modelRuntime, env);
        log("warn", "real model mode enabled (UNVERIFIED path)", { baseUrl: env["PI_SIDECAR_OPENAI_BASE_URL"] ?? "", model: env["PI_SIDECAR_OPENAI_MODEL"] ?? "" });
    }
    const reader = new LineReader(LIMITS.maxMessageBytes, (line) => handleLine(line), () => protocolError("MESSAGE_TOO_LARGE", "inbound JSONL line exceeds " + LIMITS.maxMessageBytes + " bytes and was discarded"));
    process.stdin.setEncoding("utf8");
    process.stdin.on("data", (chunk) => reader.push(chunk));
    process.stdin.on("end", () => {
        log("info", "stdin closed");
        shutdown(0);
    });
    process.stdin.on("error", (error) => {
        log("warn", "stdin error", { error: error.message });
    });
    handshakeTimer = setTimeout(() => {
        if (phase === "awaiting_hello") {
            log("error", "handshake timeout");
            protocolError("HANDSHAKE_TIMEOUT", "hello handshake not received in time", { fatal: true });
            shutdown(2);
        }
    }, LIMITS.handshakeTimeoutMs);
    handshakeTimer.unref?.();
    heartbeatTimer = setInterval(() => {
        if (phase !== "ready")
            return;
        if (activeRun) {
            activeRun.heartbeat();
        }
        else {
            writeMessage({ v: PROTOCOL_VERSION, type: "heartbeat", ts: Date.now(), active: false });
        }
    }, LIMITS.heartbeatMs);
    heartbeatTimer.unref?.();
    log("info", "sidecar booted", {
        node: process.versions.node,
        pid: process.pid,
        protocolVersion: PROTOCOL_VERSION,
        toolExecMode,
        workdir,
        agentDir,
    });
}
process.on("uncaughtException", (error) => {
    log("error", "uncaughtException", { error: error.message });
    protocolError("INTERNAL", "sidecar internal error: " + truncate(error.message, 200), { fatal: true });
    shutdown(1);
});
process.on("unhandledRejection", (reason) => {
    log("error", "unhandledRejection", { error: reason instanceof Error ? reason.message : String(reason) });
});
process.on("SIGINT", () => shutdown(130));
process.on("SIGTERM", () => shutdown(143));
boot().catch((error) => {
    log("error", "sidecar boot failed", { error: error instanceof Error ? error.message : String(error) });
    protocolError("INTERNAL", "sidecar boot failed", { fatal: true });
    shutdown(2);
});
