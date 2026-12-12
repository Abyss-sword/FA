/**
 * FA Pi Sidecar - JSONL protocol v1 constants, errors and validation helpers.
 *
 * stdout carries protocol JSON only. stderr carries sanitized logs and metrics.
 * Every message is a single UTF-8 JSON object on one line.
 */
export const PROTOCOL_VERSION = 1;
function envInt(name, fallback) {
    const raw = process.env[name];
    if (raw === undefined || raw.trim() === "")
        return fallback;
    const parsed = Number(raw);
    return Number.isFinite(parsed) && parsed > 0 ? Math.floor(parsed) : fallback;
}
export const LIMITS = {
    /** Maximum bytes of a single inbound/outbound JSONL line. */
    maxMessageBytes: 256 * 1024,
    /** Maximum UTF-8 bytes of run.start.userText. */
    maxUserTextBytes: 16 * 1024,
    /** Maximum UTF-8 bytes of a tool.result payload produced by Java. */
    maxToolResultBytes: 128 * 1024,
    /** Hard upper bounds for run budgets. */
    maxToolCalls: 32,
    defaultToolCalls: 8,
    maxTurns: 24,
    defaultTurns: 6,
    defaultDeadlineMs: 120_000,
    maxDeadlineMs: 600_000,
    toolResultTimeoutMs: 5_000,
    heartbeatMs: envInt("PI_SIDECAR_HEARTBEAT_MS", 5_000),
    handshakeTimeoutMs: envInt("PI_SIDECAR_HANDSHAKE_TIMEOUT_MS", 15_000),
};
export const TOOL_NAMES = [
    "today_summary",
    "analysis_query",
    "weekly_review",
    "nutrition_targets",
    "training_history",
    "muscle_volume",
    "diet_summary",
    "body_metrics",
    "schedule_query",
    "memory_search",
    "run_skill",
    "profile_summary",
    "propose_schedule_weight_adjustment",
];
export class ProtocolError extends Error {
    code;
    fatal;
    constructor(code, message, fatal = false) {
        super(message);
        this.name = "ProtocolError";
        this.code = code;
        this.fatal = fatal;
    }
}
export function isJsonObject(value) {
    return typeof value === "object" && value !== null && !Array.isArray(value);
}
export function utf8Bytes(text) {
    return Buffer.byteLength(text, "utf8");
}
export function truncate(text, max) {
    const value = String(text);
    return value.length <= max ? value : value.slice(0, max) + "...";
}
export function optionalString(obj, field, maxBytes = 4096) {
    const value = obj[field];
    if (value === undefined || value === null)
        return undefined;
    if (typeof value !== "string")
        throw new ProtocolError("INVALID_ARGUMENT", `field "${field}" must be a string`);
    if (utf8Bytes(value) > maxBytes)
        throw new ProtocolError("INVALID_ARGUMENT", `field "${field}" exceeds ${maxBytes} bytes`);
    return value;
}
export function requiredString(obj, field, maxBytes = 4096) {
    const value = optionalString(obj, field, maxBytes);
    if (value === undefined || value.length === 0)
        throw new ProtocolError("INVALID_ARGUMENT", `field "${field}" is required`);
    return value;
}
export function optionalObject(obj, field) {
    const value = obj[field];
    if (value === undefined || value === null)
        return undefined;
    if (!isJsonObject(value))
        throw new ProtocolError("INVALID_ARGUMENT", `field "${field}" must be an object`);
    return value;
}
export function optionalInt(obj, field, min, max) {
    const value = obj[field];
    if (value === undefined || value === null)
        return undefined;
    if (typeof value !== "number" || !Number.isInteger(value) || value < min || value > max) {
        throw new ProtocolError("INVALID_ARGUMENT", `field "${field}" must be an integer in [${min}, ${max}]`);
    }
    return value;
}
export function ensureObject(value, what) {
    if (!isJsonObject(value))
        throw new ProtocolError("INVALID_ARGUMENT", `${what} must be a JSON object`);
    return value;
}
