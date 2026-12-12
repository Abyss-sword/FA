import { spawn } from "node:child_process";
import { mkdirSync } from "node:fs";
import { join } from "node:path";

const root = process.cwd();
const work = join(root, "work");
const home = join(work, "home-sandbox");
mkdirSync(join(work, "agent-home"), { recursive: true });
mkdirSync(home, { recursive: true });

const child = spawn(process.execPath, [join(root, "dist", "main.js")], {
  cwd: work,
  env: {
    SystemRoot: process.env.SystemRoot ?? "C:\\Windows",
    TEMP: process.env.TEMP ?? work,
    TMP: process.env.TMP ?? work,
    HOME: home,
    USERPROFILE: home,
    PI_SIDECAR_WORKDIR: work,
    PI_SIDECAR_AGENT_DIR: join(work, "agent-home"),
    PI_SIDECAR_TOOL_EXEC: "local",
    PI_SIDECAR_HEARTBEAT_MS: "300",
  },
  stdio: ["pipe", "pipe", "pipe"],
});

let buf = "";
const messages = [];
const waiters = [];
child.stdout.setEncoding("utf8");
child.stdout.on("data", (chunk) => {
  buf += chunk;
  let i;
  while ((i = buf.indexOf("\n")) >= 0) {
    const line = buf.slice(0, i).trim();
    buf = buf.slice(i + 1);
    if (!line) continue;
    try {
      const msg = JSON.parse(line);
      messages.push(msg);
      for (let w = waiters.length - 1; w >= 0; w -= 1) {
        if (waiters[w].pred(msg)) { waiters[w].resolve(msg); waiters.splice(w, 1); }
      }
    } catch { console.log("BAD LINE:", line.slice(0, 120)); }
  }
});
child.stderr.setEncoding("utf8");
child.stderr.on("data", (chunk) => process.stderr.write("[sidecar] " + chunk));

function waitFor(pred, timeoutMs = 15000, label = "message") {
  return new Promise((resolve, reject) => {
    const found = messages.find(pred);
    if (found) return resolve(found);
    const timer = setTimeout(() => { reject(new Error("timeout waiting for " + label)); }, timeoutMs);
    waiters.push({ pred, resolve: (m) => { clearTimeout(timer); resolve(m); } });
  });
}
function send(msg) { child.stdin.write(JSON.stringify(msg) + "\n"); }
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

try {
  send({ v: 1, type: "hello", id: "h-1", protocolVersion: 1, client: { name: "smoke" } });
  const ready = await waitFor((m) => m.type === "ready", 15000, "ready");
  console.log("READY:", JSON.stringify({ tools: ready.capabilities.tools, model: ready.capabilities.model, sysBytes: ready.capabilities.systemPrompt.bytes, menu: ready.capabilities.toolExecMode, envKeys: ready.isolation.envKeys.length }));

  send({ v: 1, type: "run.start", id: "r1", runId: "run-1", userText: "分析近四周卧推", budget: { deadlineMs: 10000 }, options: { script: "simple" } });
  const started = await waitFor((m) => m.type === "run.started" && m.runId === "run-1", 10000, "run.started");
  console.log("STARTED seq:", started.seq);
  const completed = await waitFor((m) => m.type === "run.completed" && m.runId === "run-1", 20000, "run.completed");
  const deltas = messages.filter((m) => m.type === "text.delta" && m.runId === "run-1");
  console.log("COMPLETED seq:", completed.seq, "deltas:", deltas.length, "text:", deltas.map((d) => d.text).join("").slice(0, 40));

  send({ v: 1, type: "run.start", id: "r2", runId: "run-2", userText: "tools", budget: { deadlineMs: 10000 }, options: { script: "tool" } });
  await waitFor((m) => m.type === "tool.call" && m.runId === "run-2", 10000, "tool.call");
  const call = messages.find((m) => m.type === "tool.call" && m.runId === "run-2");
  console.log("TOOL CALL:", call.name, call.callId, JSON.stringify(call.args).slice(0, 80));
  // local mode: sidecar executes itself; no tool.result needed
  const done2 = await waitFor((m) => m.type === "run.completed" && m.runId === "run-2", 20000, "run2");
  console.log("RUN2 done:", done2.seq);

  send({ v: 1, type: "run.start", id: "r3", runId: "run-3", userText: "bad tools", budget: { deadlineMs: 10000 }, options: { script: "unknown_tool" } });
  const rejected = await waitFor((m) => m.type === "tool.rejected" && m.runId === "run-3", 10000, "tool.rejected");
  console.log("REJECTED:", rejected.name, rejected.reason);
  await waitFor((m) => m.type === "run.completed" && m.runId === "run-3", 20000, "run3");

  send({ v: 1, type: "run.start", id: "r4", runId: "run-4", userText: "cancel", budget: { deadlineMs: 20000 }, options: { script: "slow_text" } });
  await waitFor((m) => m.type === "text.delta" && m.runId === "run-4", 10000, "delta4");
  send({ v: 1, type: "run.cancel", id: "c4", runId: "run-4" });
  const cancelled = await waitFor((m) => m.type === "run.cancelled" && m.runId === "run-4", 10000, "cancelled");
  console.log("CANCELLED:", cancelled.reason, cancelled.seq);
  await sleep(1500);
  console.log("events after cancel:", JSON.stringify(messages.filter((m) => m.runId === "run-4").map((m) => m.type + ":" + m.seq)));

  send({ v: 1, type: "shutdown" });
  await new Promise((r) => child.on("exit", (code, sig) => { console.log("EXIT:", code, sig); r(); }));
} catch (error) {
  console.error("SMOKE FAILED:", error);
  child.kill();
  process.exitCode = 1;
}
