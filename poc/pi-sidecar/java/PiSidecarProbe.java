import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * FitnessAnalyzer 3.0 M0 - Pi Agent sidecar cross-process probe (pure JDK).
 *
 * Starts the Node sidecar with ProcessBuilder using a fixed absolute node path,
 * an argument array (no shell), a minimal environment and a dedicated working
 * directory, then drives the JSONL v1 protocol over stdin/stdout.
 *
 * No third-party libraries; a minimal JSON parser/writer is included.
 * Evidence (PASS/FAIL matrix + timings) is written to build/.
 */
public final class PiSidecarProbe {

    static final int PROTOCOL_VERSION = 1;
    static final long HANDSHAKE_TIMEOUT_MS = 20000;
    static final long RUN_TIMEOUT_MS = 20000;

    static Path root;
    static Path workDir;
    static Path agentHome;
    static Path homeSandbox;
    static Path buildDir;
    static String nodePath = "";
    static String nodeVersion = "unknown";
    static final String JAVA_VERSION = System.getProperty("java.version", "unknown");

    static final List<Test> TESTS = new ArrayList<>();
    static final List<Map<String, Object>> RESULTS = new ArrayList<>();
    static final Map<String, Object> METRICS = new LinkedHashMap<>();
    static final long PROBE_STARTED_AT = System.nanoTime();

    interface Body { void run() throws Exception; }
    record Test(String id, String name, Body body) {}

    public static void main(String[] args) throws Exception {
        root = Paths.get(System.getProperty("probe.root", System.getProperty("user.dir"))).toAbsolutePath().normalize();
        if (!Files.isDirectory(root.resolve("dist")) && root.getParent() != null && Files.isDirectory(root.getParent().resolve("dist"))) {
            root = root.getParent();
        }
        if (!Files.isDirectory(root.resolve("dist"))) {
            System.err.println("[probe] dist/ not found under " + root + "; build the sidecar first");
            System.exit(2);
        }
        String configuredNode = System.getProperty("probe.node", "");
        if (configuredNode.isEmpty()) {
            System.err.println("[probe] missing -Dprobe.node=<absolute node.exe>");
            System.exit(2);
        }
        nodePath = Paths.get(configuredNode).toAbsolutePath().normalize().toString();
        if (!Files.isRegularFile(Paths.get(nodePath))) {
            System.err.println("[probe] node executable not found: " + nodePath);
            System.exit(2);
        }
        nodeVersion = capture(List.of(nodePath, "--version")).trim();
        workDir = root.resolve("work");
        agentHome = workDir.resolve("agent-home");
        homeSandbox = workDir.resolve("home-sandbox");
        buildDir = root.resolve("build");
        Files.createDirectories(agentHome);
        Files.createDirectories(homeSandbox);
        Files.createDirectories(buildDir);

        System.out.println("=== FA 3.0 M0 Pi Agent sidecar probe ===");
        System.out.println("root      : " + root);
        System.out.println("node      : " + nodePath + " (" + nodeVersion + ")");
        System.out.println("java      : " + JAVA_VERSION);
        System.out.println("workdir   : " + workDir);
        System.out.println("sandbox   : " + homeSandbox);
        System.out.println();

        registerTests();
        for (Test test : TESTS) {
            runTest(test);
        }

        long pass = RESULTS.stream().filter(r -> Boolean.TRUE.equals(r.get("pass"))).count();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", RESULTS.size());
        summary.put("pass", pass);
        summary.put("fail", RESULTS.size() - pass);
        summary.put("durationMs", roundMs((System.nanoTime() - PROBE_STARTED_AT) / 1_000_000.0));

        Map<String, Object> environment = new LinkedHashMap<>();
        environment.put("os", System.getProperty("os.name", "?") + " " + System.getProperty("os.version", "?"));
        environment.put("javaVersion", JAVA_VERSION);
        environment.put("nodePath", nodePath);
        environment.put("nodeVersion", nodeVersion);
        environment.put("root", root.toString());
        environment.put("protocolVersion", PROTOCOL_VERSION);

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("generatedAt", Instant.now().toString());
        report.put("environment", environment);
        report.put("summary", summary);
        report.put("tests", RESULTS);
        report.put("metrics", METRICS);
        Files.writeString(buildDir.resolve("probe-results.json"), Json.write(report) + "\n", StandardCharsets.UTF_8);
        Files.writeString(buildDir.resolve("probe-report.md"), renderMarkdown(report), StandardCharsets.UTF_8);

        printMatrix(summary);
        System.out.println();
        System.out.println("artifacts: " + buildDir.resolve("probe-results.json"));
        System.out.println("artifacts: " + buildDir.resolve("probe-report.md"));
        System.exit(pass == RESULTS.size() ? 0 : 1);
    }

    static void registerTests() {
        add("T01", "handshake/ready capabilities", PiSidecarProbe::testHandshake);
        add("T02", "hello with v=2 rejected fatally", PiSidecarProbe::testHelloVersionRejected);
        add("T03", "hello with unsupported protocolVersion rejected", PiSidecarProbe::testHelloProtocolMismatch);
        add("T04", "ping before hello rejected with NOT_READY", PiSidecarProbe::testNotReady);
        add("T05", "simple run streaming + seq monotonic", PiSidecarProbe::testSimpleRun);
        add("T06", "tool loop echo + query_training_history", PiSidecarProbe::testToolLoop);
        add("T07", "tool call determinism across runs", PiSidecarProbe::testToolDeterminism);
        add("T08", "unknown tools bash/read/execute_sql rejected", PiSidecarProbe::testUnknownTools);
        add("T09", "malicious/extra/cross-field args rejected", PiSidecarProbe::testMaliciousArgs);
        add("T10", "invalid JSON + unknown type rejected, connection alive", PiSidecarProbe::testInvalidJsonAndUnknownType);
        add("T11", "per-message version mismatch rejected", PiSidecarProbe::testMessageVersionMismatch);
        add("T12", "oversized message rejected, connection alive", PiSidecarProbe::testOversizedMessage);
        add("T13", "duplicate runId / busy run rejected", PiSidecarProbe::testDuplicateRun);
        add("T14", "cancel mid-stream -> run.cancelled only", PiSidecarProbe::testCancelMidStream);
        add("T15", "cancel before delayed tool -> no late tool.call", PiSidecarProbe::testCancelBeforeDelayedTool);
        add("T16", "cancel during tool wait -> late tool.result rejected", PiSidecarProbe::testCancelDuringToolWait);
        add("T17", "run deadline -> run.error TIMEOUT", PiSidecarProbe::testDeadline);
        add("T18", "tool.result timeout + late result rejected", PiSidecarProbe::testToolResultTimeout);
        add("T19", "duplicate tool.result rejected", PiSidecarProbe::testDuplicateToolResult);
        add("T20", "unknown callId rejected", PiSidecarProbe::testUnknownCallId);
        add("T21", "tool call budget -> run.error TOOL_CALL_LIMIT", PiSidecarProbe::testToolCallLimit);
        add("T22", "run budget/script validation", PiSidecarProbe::testBudgetValidation);
        add("T23", "heartbeat events during run", PiSidecarProbe::testHeartbeat);
        add("T24", "kill sidecar then restart and re-handshake", PiSidecarProbe::testKillRestart);
        add("T25", "graceful shutdown exit code 0", PiSidecarProbe::testShutdown);
        add("T26", "late tool.call after run terminal rejected by Java", PiSidecarProbe::testLateToolCallFault);
        add("T27", "malicious tool args rejected by Java validator", PiSidecarProbe::testJavaValidatorFault);
        add("T28", "isolation: no ~/.pi, no user config dirs", PiSidecarProbe::testIsolation);
        add("T29", "cold start (7x) P50/P95", PiSidecarProbe::testColdStart);
        add("T30", "local tool round trip (22x) P50/P95", PiSidecarProbe::testToolLatency);
    }

    static void add(String id, String name, Body body) {
        TESTS.add(new Test(id, name, body));
    }

    static void runTest(Test test) {
        System.out.print("[RUN ] " + test.id + " " + test.name + " ... ");
        long started = System.nanoTime();
        try {
            test.body().run();
            RESULTS.add(result(test, true, "", ms(started)));
            System.out.println("PASS (" + fmt(ms(started)) + " ms)");
        } catch (Throwable error) {
            String detail = error.getMessage() == null ? error.toString() : error.getMessage();
            RESULTS.add(result(test, false, detail, ms(started)));
            System.out.println("FAIL: " + detail);
        }
    }

    static Map<String, Object> result(Test test, boolean pass, String detail, double durationMs) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", test.id());
        row.put("name", test.name());
        row.put("pass", pass);
        row.put("status", pass ? "PASS" : "FAIL");
        row.put("detail", detail);
        row.put("durationMs", roundMs(durationMs));
        return row;
    }

    static void testHandshake() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t01", Map.of())) {
            Map<String, Object> ready = sidecar.handshake();
            checkEq("ready.id", "h-t01-1", str(ready, "id"));
            checkEq("protocolVersion", (long) PROTOCOL_VERSION, num(ready, "protocolVersion"));
            Map<String, Object> caps = map(ready, "capabilities");
            checkEq("streaming", true, bool(caps, "streaming"));
            checkEq("cancel", true, bool(caps, "cancel"));
            checkEq("heartbeat", true, bool(caps, "heartbeat"));
            checkEq("vision", false, bool(caps, "vision"));
            checkEq("sessionPersistence", "in-memory", str(caps, "sessionPersistence"));
            checkListEquals("tools", list(caps, "tools"), List.of("echo", "query_training_history"));
            Map<String, Object> model = map(caps, "model");
            checkEq("model.mode", "mock", str(model, "mode"));
            checkEq("model.realModelEnabled", false, bool(model, "realModelEnabled"));
            Map<String, Object> prompt = map(caps, "systemPrompt");
            check(str(prompt, "preview").contains("FitnessAnalyzer"), "system prompt preview missing FitnessAnalyzer");
            checkEq("systemPrompt.overriddenFromPiDefault", true, bool(prompt, "overriddenFromPiDefault"));
            check(((Number) prompt.get("bytes")).longValue() > 200, "system prompt unexpectedly short");
            Map<String, Object> isolation = map(ready, "isolation");
            checkEq("isolation.home", homeSandbox.toString(), str(isolation, "home"));
            checkEq("isolation.userProfile", homeSandbox.toString(), str(isolation, "userProfile"));
            checkEq("isolation.cwd", workDir.toString(), str(isolation, "cwd"));
            checkEq("loadsUserPiConfig", false, bool(isolation, "loadsUserPiConfig"));
            checkEq("loadsExtensions", false, bool(isolation, "loadsExtensions"));
            checkEq("loadsSkills", false, bool(isolation, "loadsSkills"));
            checkEq("loadsMcp", false, bool(isolation, "loadsMcp"));
            checkEq("builtinToolsEnabled", false, bool(isolation, "builtinToolsEnabled"));
            check(list(isolation, "shellFileSqlTools").isEmpty(), "shellFileSqlTools must be empty");
            List<Object> envKeys = list(isolation, "envKeys");
            check(envKeys.size() <= 24, "minimal env inherited too many keys: " + envKeys.size());
            Map<String, Object> runtime = map(ready, "runtime");
            checkEq("runtime.version", "0.83.0", str(runtime, "version"));
            checkEq("runtime.node", nodeVersion.trim().replaceAll("^v", ""), str(runtime, "node"));
            Map<String, Object> memory = map(ready, "memory");
            METRICS.put("sidecarRssBytes", num(memory, "rssBytes"));
            METRICS.put("sidecarHeapUsedBytes", num(memory, "heapUsedBytes"));
            METRICS.put("sidecarEnvKeys", envKeys);
            String encoded = Json.write(ready).toLowerCase(Locale.ROOT);
            for (String forbidden : List.of("\"read\"", "\"bash\"", "\"edit\"", "\"write\"", "\"shell\"", "\"sql\"")) {
                check(!encoded.contains(forbidden), "ready must not advertise tool " + forbidden);
            }
            sidecar.gracefulClose();
        }
    }

    static void testHelloVersionRejected() throws Exception {
        Sidecar sidecar = Sidecar.start("t02", Map.of());
        try {
            sidecar.send(obj("v", 2, "type", "hello", "id", "h-t02", "protocolVersion", 2));
            Map<String, Object> error = sidecar.await(m -> "error".equals(str(m, "type")), 10000, "version error");
            checkEq("code", "VERSION_UNSUPPORTED", str(error, "code"));
            checkEq("fatal", true, bool(error, "fatal"));
            checkEq("exitCode", 1, sidecar.waitExit(5000));
        } finally {
            sidecar.kill();
        }
    }

    static void testHelloProtocolMismatch() throws Exception {
        Sidecar sidecar = Sidecar.start("t03", Map.of());
        try {
            sidecar.send(obj("v", 1, "type", "hello", "id", "h-t03", "protocolVersion", 9));
            Map<String, Object> error = sidecar.await(m -> "error".equals(str(m, "type")), 10000, "protocol error");
            checkEq("code", "PROTOCOL_VERSION_UNSUPPORTED", str(error, "code"));
            checkEq("fatal", true, bool(error, "fatal"));
            checkEq("exitCode", 1, sidecar.waitExit(5000));
        } finally {
            sidecar.kill();
        }
    }

    static void testNotReady() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t04", Map.of())) {
            sidecar.send(obj("v", 1, "type", "ping", "id", "p1"));
            Map<String, Object> error = sidecar.await(m -> "error".equals(str(m, "type")), 5000, "NOT_READY error");
            checkEq("code", "NOT_READY", str(error, "code"));
            sidecar.handshake();
            sidecar.send(obj("v", 1, "type", "ping", "id", "p2"));
            Map<String, Object> pong = sidecar.await(m -> "pong".equals(str(m, "type")), 5000, "pong");
            checkEq("pong.id", "p2", str(pong, "id"));
            sidecar.gracefulClose();
        }
    }

    static void testSimpleRun() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t05", Map.of())) {
            sidecar.handshake();
            String runId = "run-t05";
            sidecar.send(runStart("r-t05", runId, "analyze four weeks of bench", 10000, "simple"));
            Map<String, Object> started = sidecar.await(m -> runId.equals(m.get("runId")) && "run.started".equals(str(m, "type")), 10000, "run.started");
            checkEq("run.started.seq", 1L, num(started, "seq"));
            Map<String, Object> terminal = sidecar.awaitTerminal(runId, RUN_TIMEOUT_MS);
            checkEq("terminal.type", "run.completed", str(terminal, "type"));
            checkEq("status", "success", str(terminal, "status"));
            List<Map<String, Object>> deltas = sidecar.messagesFor(runId, "text.delta");
            check(deltas.size() >= 2, "expected streaming deltas, got " + deltas.size());
            StringBuilder text = new StringBuilder();
            for (Map<String, Object> delta : deltas) {
                text.append(str(delta, "text"));
            }
            check(text.toString().contains("当前训练记录不足"), "unexpected streamed text: " + text);
            assertSeqMonotonic(sidecar, runId);
            assertAllProtocolV(sidecar);
            Thread.sleep(300);
            checkEq("run.completed count", 1L, (long) sidecar.messagesFor(runId, "run.completed").size());
            check(sidecar.messagesFor(runId, "run.error").isEmpty(), "unexpected run.error");
            sidecar.gracefulClose();
        }
    }

    static void testToolLoop() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t06", Map.of())) {
            sidecar.handshake();
            String runId = "run-t06";
            sidecar.send(runStart("r-t06", runId, "query recent bench history", 15000, "tool"));
            Map<String, Object> terminal = driveRun(sidecar, runId, (s, call) -> {
                Map<String, Object> args = map(call, "args");
                checkEq("tool.name", "query_training_history", str(call, "name"));
                checkEq("exerciseId", "ex-bench", str(args, "exerciseId"));
                String violation = validateToolCall(str(call, "name"), args);
                check(violation == null, "Java validator rejected valid args: " + violation);
                s.sendToolResult(str(call, "callId"), true, fixtureHistory(args), null, null);
            });
            checkEq("terminal.type", "run.completed", str(terminal, "type"));
            List<Map<String, Object>> calls = sidecar.messagesFor(runId, "tool.call");
            checkEq("tool.call count", 1L, (long) calls.size());
            Map<String, Object> call = calls.get(0);
            Map<String, Object> fixture = fixtureHistory(map(call, "args"));
            checkEq("fixture.dataQuality", "OK", str(fixture, "dataQuality"));
            checkEq("fixture.synthetic", true, bool(fixture, "synthetic"));
            checkEq("fixture.items", 4L, (long) list(fixture, "items").size());
            check(!sidecar.messagesFor(runId, "text.delta").isEmpty(), "expected text after tool result");
            long toolSeq = num(call, "seq");
            long completedSeq = num(terminal, "seq");
            check(toolSeq > num(sidecar.messagesFor(runId, "run.started").get(0), "seq"), "tool.call must come after run.started");
            check(completedSeq > toolSeq, "run.completed must come after tool.call");
            assertSeqMonotonic(sidecar, runId);
            sidecar.gracefulClose();
        }
    }

    static void testToolDeterminism() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t07", Map.of())) {
            sidecar.handshake();
            String firstArgs = runEchoArgs(sidecar, "run-t07a");
            String secondArgs = runEchoArgs(sidecar, "run-t07b");
            checkEq("tool.args deterministic", firstArgs, secondArgs);
            sidecar.gracefulClose();
        }
    }

    static String runEchoArgs(Sidecar sidecar, String runId) throws Exception {
        sidecar.send(runStart("req-" + runId, runId, "echo", 15000, "echo"));
        Map<String, Object> terminal = driveRun(sidecar, runId, (s, call) -> {
            Map<String, Object> args = map(call, "args");
            checkEq("echo tool", "echo", str(call, "name"));
            s.sendToolResult(str(call, "callId"), true, echoResult(str(args, "text")), null, null);
        });
        checkEq("terminal", "run.completed", str(terminal, "type"));
        Map<String, Object> call = sidecar.messagesFor(runId, "tool.call").get(0);
        return Json.write(call.get("args"));
    }

    static void testUnknownTools() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t08", Map.of())) {
            sidecar.handshake();
            for (String script : List.of("unknown_tool", "unknown_read", "unknown_sql")) {
                String runId = "run-t08-" + script;
                sidecar.send(runStart("req-" + runId, runId, "try unsafe tool", 15000, script));
                Map<String, Object> terminal = driveRun(sidecar, runId, (s, call) -> {
                    throw new AssertionError("no tool.call should be emitted for unknown tools, got " + Json.write(call));
                });
                checkEq("terminal", "run.completed", str(terminal, "type"));
                List<Map<String, Object>> rejected = sidecar.messagesFor(runId, "tool.rejected");
                check(!rejected.isEmpty(), "expected tool.rejected for " + script);
                for (Map<String, Object> event : rejected) {
                    checkEq("reason", "UNKNOWN_TOOL", str(event, "reason"));
                    check(sidecar.messagesFor(runId, "tool.call").isEmpty(), "unknown tool must not reach tool.call");
                }
            }
            sidecar.gracefulClose();
        }
    }

    static void testMaliciousArgs() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t09", Map.of())) {
            sidecar.handshake();
            for (String script : List.of("bad_args", "extra_args", "cross_field")) {
                String runId = "run-t09-" + script;
                sidecar.send(runStart("req-" + runId, runId, "inject args", 15000, script));
                Map<String, Object> terminal = driveRun(sidecar, runId, (s, call) -> {
                    throw new AssertionError("invalid args must be rejected before tool.call: " + Json.write(call));
                });
                checkEq("terminal", "run.completed", str(terminal, "type"));
                List<Map<String, Object>> rejected = sidecar.messagesFor(runId, "tool.rejected");
                check(!rejected.isEmpty(), "expected tool.rejected for " + script);
                checkEq("reason", "INVALID_ARGUMENT", str(rejected.get(0), "reason"));
                check(sidecar.messagesFor(runId, "tool.call").isEmpty(), "invalid args must not produce tool.call");
            }
            sidecar.gracefulClose();
        }
    }

    static void testInvalidJsonAndUnknownType() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t10", Map.of())) {
            sidecar.handshake();
            sidecar.sendRaw("this is not json");
            sidecar.await(m -> "error".equals(str(m, "type")) && "INVALID_JSON".equals(str(m, "code")), 5000, "INVALID_JSON");
            sidecar.send(obj("v", 1, "type", "definitely.unknown", "id", "u1"));
            Map<String, Object> unknown = sidecar.await(m -> "error".equals(str(m, "type")) && "UNKNOWN_TYPE".equals(str(m, "code")), 5000, "UNKNOWN_TYPE");
            check(str(unknown, "message").contains("definitely.unknown"), "unknown type message should name the type");
            sidecar.send(obj("v", 1, "type", "ping", "id", "p-after-errors"));
            sidecar.await(m -> "pong".equals(str(m, "type")), 5000, "pong");
            String runId = "run-t10";
            sidecar.send(runStart("r-t10", runId, "still works", 10000, "simple"));
            checkEq("terminal", "run.completed", str(sidecar.awaitTerminal(runId, RUN_TIMEOUT_MS), "type"));
            sidecar.gracefulClose();
        }
    }

    static void testMessageVersionMismatch() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t11", Map.of())) {
            sidecar.handshake();
            Map<String, Object> request = runStart("r-t11-bad", "run-t11-bad", "bad version", 10000, "simple");
            request.put("v", 2);
            sidecar.send(request);
            Map<String, Object> error = sidecar.await(m -> "error".equals(str(m, "type")) && "VERSION_UNSUPPORTED".equals(str(m, "code")), 5000, "VERSION_UNSUPPORTED");
            checkEq("fatal", false, bool(error, "fatal"));
            check(sidecar.messagesFor("run-t11-bad", "run.started").isEmpty(), "no run must start on version mismatch");
            String runId = "run-t11-ok";
            sidecar.send(runStart("r-t11-ok", runId, "ok", 10000, "simple"));
            checkEq("terminal", "run.completed", str(sidecar.awaitTerminal(runId, RUN_TIMEOUT_MS), "type"));
            sidecar.gracefulClose();
        }
    }

    static void testOversizedMessage() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t12", Map.of())) {
            sidecar.handshake();
            StringBuilder pad = new StringBuilder();
            for (int i = 0; i < 300 * 1024; i++) pad.append('a');
            sidecar.sendRaw(Json.write(obj("v", 1, "type", "ping", "id", "huge", "pad", pad.toString())));
            Map<String, Object> error = sidecar.await(m -> "error".equals(str(m, "type")) && "MESSAGE_TOO_LARGE".equals(str(m, "code")), 10000, "MESSAGE_TOO_LARGE");
            check(str(error, "message").contains("262144"), "oversize error should report the limit");
            sidecar.send(obj("v", 1, "type", "ping", "id", "p-after-oversize"));
            sidecar.await(m -> "pong".equals(str(m, "type")), 5000, "pong after oversize");
            String runId = "run-t12";
            sidecar.send(runStart("r-t12", runId, "ok", 10000, "simple"));
            checkEq("terminal", "run.completed", str(sidecar.awaitTerminal(runId, RUN_TIMEOUT_MS), "type"));
            sidecar.gracefulClose();
        }
    }

    static void testDuplicateRun() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t13", Map.of())) {
            sidecar.handshake();
            String runId = "run-t13";
            sidecar.send(runStart("r-t13-a", runId, "slow", 20000, "slow_text"));
            sidecar.await(m -> runId.equals(m.get("runId")) && "text.delta".equals(str(m, "type")), 10000, "delta");
            sidecar.send(runStart("r-t13-b", runId, "again", 10000, "simple"));
            Map<String, Object> busy = sidecar.await(m -> "error".equals(str(m, "type")) && "RUN_ALREADY_ACTIVE".equals(str(m, "code")), 5000, "RUN_ALREADY_ACTIVE");
            checkEq("id echoed", "r-t13-b", str(busy, "id"));
            sidecar.send(obj("v", 1, "type", "run.cancel", "id", "cancel-13", "runId", runId));
            sidecar.awaitTerminal(runId, 10000);
            ensureIdle(sidecar, 8000);
            sidecar.send(runStart("r-t13-c", runId, "reuse", 10000, "simple"));
            Map<String, Object> duplicate = sidecar.await(m -> "error".equals(str(m, "type")) && "DUPLICATE_RUN_ID".equals(str(m, "code")), 5000, "DUPLICATE_RUN_ID");
            checkEq("id echoed", "r-t13-c", str(duplicate, "id"));
            sidecar.gracefulClose();
        }
    }

    static void testCancelMidStream() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t14", Map.of())) {
            sidecar.handshake();
            String runId = "run-t14";
            sidecar.send(runStart("r-t14", runId, "cancel me", 30000, "slow_text"));
            sidecar.await(m -> runId.equals(m.get("runId")) && "text.delta".equals(str(m, "type")), 10000, "first delta");
            long cancelSentAt = System.nanoTime();
            sidecar.send(obj("v", 1, "type", "run.cancel", "id", "cancel-t14", "runId", runId));
            Map<String, Object> cancelled = sidecar.await(m -> runId.equals(m.get("runId")) && "run.cancelled".equals(str(m, "type")), 5000, "run.cancelled");
            METRICS.put("cancelMidStreamLatencyMs", roundMs((System.nanoTime() - cancelSentAt) / 1_000_000.0));
            checkEq("reason", "CLIENT_CANCELLED", str(cancelled, "reason"));
            check(sidecar.messagesFor(runId, "run.completed").isEmpty(), "cancelled run must not complete");
            check(sidecar.messagesFor(runId, "run.error").isEmpty(), "cancelled run must not error");
            int before = sidecar.messagesFor(runId).size();
            Thread.sleep(1200);
            checkEq("no events after run.cancelled", (long) before, (long) sidecar.messagesFor(runId).size());
            assertSeqMonotonic(sidecar, runId);
            ensureIdle(sidecar, 8000);
            sidecar.gracefulClose();
        }
    }

    static void testCancelBeforeDelayedTool() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t15", Map.of())) {
            sidecar.handshake();
            String runId = "run-t15";
            sidecar.send(runStart("r-t15", runId, "cancel before tool", 30000, "delayed_tool"));
            sidecar.await(m -> runId.equals(m.get("runId")) && "run.started".equals(str(m, "type")), 10000, "run.started");
            Thread.sleep(300);
            sidecar.send(obj("v", 1, "type", "run.cancel", "id", "cancel-t15", "runId", runId));
            sidecar.await(m -> runId.equals(m.get("runId")) && "run.cancelled".equals(str(m, "type")), 5000, "run.cancelled");
            Thread.sleep(1800);
            check(sidecar.messagesFor(runId, "tool.call").isEmpty(), "late tool.call after cancel must be suppressed by sidecar");
            check(sidecar.messagesFor(runId, "run.completed").isEmpty(), "cancelled run must not complete");
            ensureIdle(sidecar, 10000);
            sidecar.gracefulClose();
        }
    }

    static void testCancelDuringToolWait() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t16", Map.of())) {
            sidecar.handshake();
            String runId = "run-t16";
            sidecar.send(runStart("r-t16", runId, "cancel during tool", 30000, "echo"));
            Map<String, Object> call = sidecar.await(m -> runId.equals(m.get("runId")) && "tool.call".equals(str(m, "type")), 10000, "tool.call");
            sidecar.send(obj("v", 1, "type", "run.cancel", "id", "cancel-t16", "runId", runId));
            sidecar.await(m -> runId.equals(m.get("runId")) && "run.cancelled".equals(str(m, "type")), 5000, "run.cancelled");
            int before = sidecar.messagesFor(runId).size();
            sidecar.sendToolResult(str(call, "callId"), true, echoResult("late"), null, null);
            Map<String, Object> late = sidecar.await(m -> "error".equals(str(m, "type")) && List.of("LATE_TOOL_RESULT", "NO_ACTIVE_RUN", "UNKNOWN_CALL_ID").contains(str(m, "code")), 5000, "late tool.result rejection");
            check(List.of("LATE_TOOL_RESULT", "NO_ACTIVE_RUN", "UNKNOWN_CALL_ID").contains(str(late, "code")), "unexpected late-result code: " + str(late, "code"));
            Thread.sleep(700);
            checkEq("no run events after cancel", (long) before, (long) sidecar.messagesFor(runId).size());
            ensureIdle(sidecar, 10000);
            sidecar.gracefulClose();
        }
    }

    static void testDeadline() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t17", Map.of())) {
            sidecar.handshake();
            String runId = "run-t17";
            long sentAt = System.nanoTime();
            Map<String, Object> request = runStart("r-t17", runId, "deadline", 0, "slow_text");
            ((Map<String, Object>) request.get("budget")).put("deadlineMs", 500);
            sidecar.send(request);
            Map<String, Object> terminal = sidecar.await(m -> runId.equals(m.get("runId")) && isTerminal(m), 8000, "timeout terminal");
            double elapsed = (System.nanoTime() - sentAt) / 1_000_000.0;
            checkEq("terminal.type", "run.error", str(terminal, "type"));
            checkEq("code", "TIMEOUT", str(terminal, "code"));
            check(elapsed < 5000, "deadline not enforced in time: " + elapsed + "ms");
            METRICS.put("deadlineEnforcedMs", roundMs(elapsed));
            check(sidecar.messagesFor(runId, "run.completed").isEmpty(), "timed out run must not complete");
            ensureIdle(sidecar, 8000);
            sidecar.gracefulClose();
        }
    }

    static void testToolResultTimeout() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t18", Map.of())) {
            sidecar.handshake();
            String runId = "run-t18";
            Map<String, Object> request = runStart("r-t18", runId, "tool timeout", 15000, "echo");
            ((Map<String, Object>) request.get("budget")).put("toolResultTimeoutMs", 300);
            sidecar.send(request);
            Map<String, Object> call = sidecar.await(m -> runId.equals(m.get("runId")) && "tool.call".equals(str(m, "type")), 10000, "tool.call");
            Thread.sleep(900);
            Map<String, Object> terminal = sidecar.awaitTerminal(runId, 15000);
            checkEq("terminal", "run.completed", str(terminal, "type"));
            List<Map<String, Object>> rejected = sidecar.messagesFor(runId, "tool.rejected");
            check(!rejected.isEmpty(), "expected tool.rejected TIMEOUT");
            checkEq("reason", "TIMEOUT", str(rejected.get(0), "reason"));
            sidecar.sendToolResult(str(call, "callId"), true, echoResult("late"), null, null);
            Map<String, Object> late = sidecar.await(m -> "error".equals(str(m, "type")) && List.of("LATE_TOOL_RESULT", "NO_ACTIVE_RUN", "UNKNOWN_CALL_ID").contains(str(m, "code")), 5000, "late tool.result rejection");
            check(List.of("LATE_TOOL_RESULT", "NO_ACTIVE_RUN", "UNKNOWN_CALL_ID").contains(str(late, "code")), "unexpected late-result code: " + str(late, "code"));
            sidecar.gracefulClose();
        }
    }

    static void testDuplicateToolResult() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t19", Map.of())) {
            sidecar.handshake();
            String runId = "run-t19";
            sidecar.send(runStart("r-t19", runId, "dup result", 15000, "echo"));
            Map<String, Object> call = sidecar.await(m -> runId.equals(m.get("runId")) && "tool.call".equals(str(m, "type")), 10000, "tool.call");
            String callId = str(call, "callId");
            Map<String, Object> payload = obj("v", 1, "type", "tool.result", "callId", callId, "ok", true, "data", echoResult("first"));
            sidecar.send(payload);
            sidecar.send(payload);
            Map<String, Object> duplicate = sidecar.await(m -> "error".equals(str(m, "type")) && "DUPLICATE_TOOL_RESULT".equals(str(m, "code")), 5000, "DUPLICATE_TOOL_RESULT");
            check(str(duplicate, "message").contains(callId), "duplicate error should name callId");
            checkEq("terminal", "run.completed", str(sidecar.awaitTerminal(runId, 15000), "type"));
            sidecar.gracefulClose();
        }
    }

    static void testUnknownCallId() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t20", Map.of())) {
            sidecar.handshake();
            String runId = "run-t20";
            sidecar.send(runStart("r-t20", runId, "unknown call id", 30000, "slow_text"));
            sidecar.await(m -> runId.equals(m.get("runId")) && "run.started".equals(str(m, "type")), 10000, "run.started");
            sidecar.sendToolResult("c-does-not-exist", true, echoResult("x"), null, null);
            Map<String, Object> error = sidecar.await(m -> "error".equals(str(m, "type")) && "UNKNOWN_CALL_ID".equals(str(m, "code")), 5000, "UNKNOWN_CALL_ID");
            check(str(error, "message").contains("c-does-not-exist"), "unknown callId error should name callId");
            sidecar.send(obj("v", 1, "type", "run.cancel", "id", "cancel-t20", "runId", runId));
            sidecar.awaitTerminal(runId, 10000);
            ensureIdle(sidecar, 8000);
            sidecar.gracefulClose();
        }
    }

    static void testToolCallLimit() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t21", Map.of())) {
            sidecar.handshake();
            String runId = "run-t21";
            List<Object> script = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                script.add(obj("kind", "tool", "name", "echo", "args", obj("text", "call-" + i), "id", "tc-" + i));
            }
            script.add(obj("kind", "text", "text", "done"));
            Map<String, Object> request = obj("v", 1, "type", "run.start", "id", "r-t21", "runId", runId,
                    "userText", "budget test", "budget", obj("deadlineMs", 15000, "maxTurns", 6, "maxToolCalls", 2),
                    "options", obj("script", script));
            sidecar.send(request);
            Map<String, Object> terminal = driveRun(sidecar, runId, (s, call) -> s.sendToolResult(str(call, "callId"), true, echoResult("ok"), null, null));
            checkEq("terminal.type", "run.error", str(terminal, "type"));
            checkEq("code", "TOOL_CALL_LIMIT", str(terminal, "code"));
            checkEq("tool.call count", 2L, (long) sidecar.messagesFor(runId, "tool.call").size());
            check(sidecar.messagesFor(runId, "run.completed").isEmpty(), "budget exceeded run must not complete");
            sidecar.gracefulClose();
        }
    }

    static void testBudgetValidation() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t22", Map.of())) {
            sidecar.handshake();
            List<Object> script = new ArrayList<>();
            for (int i = 0; i < 3; i++) script.add(obj("kind", "text", "text", "turn-" + i));
            Map<String, Object> bad = obj("v", 1, "type", "run.start", "id", "r-t22", "runId", "run-t22",
                    "userText", "too many turns", "budget", obj("deadlineMs", 10000, "maxTurns", 2),
                    "options", obj("script", script));
            sidecar.send(bad);
            Map<String, Object> error = sidecar.await(m -> "error".equals(str(m, "type")) && "INVALID_ARGUMENT".equals(str(m, "code")), 5000, "INVALID_ARGUMENT");
            checkEq("id echoed", "r-t22", str(error, "id"));
            check(sidecar.messagesFor("run-t22", "run.started").isEmpty(), "invalid budget must not start run");
            Map<String, Object> huge = runStart("r-t22b", "run-t22b", "x".repeat(17000), 10000, "simple");
            sidecar.send(huge);
            Map<String, Object> sizeError = sidecar.await(m -> "error".equals(str(m, "type")) && "INVALID_ARGUMENT".equals(str(m, "code")), 5000, "userText too large");
            check(str(sizeError, "message").contains("userText"), "error should name userText");
            sidecar.gracefulClose();
        }
    }

    static void testHeartbeat() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t23", Map.of("PI_SIDECAR_HEARTBEAT_MS", "120"))) {
            sidecar.handshake();
            String runId = "run-t23";
            sidecar.send(runStart("r-t23", runId, "heartbeat", 30000, "slow_text"));
            Map<String, Object> heartbeat = sidecar.await(m -> runId.equals(m.get("runId")) && "heartbeat".equals(str(m, "type")), 5000, "heartbeat");
            checkEq("heartbeat.active", true, bool(heartbeat, "active"));
            check(num(heartbeat, "seq") > 0, "run heartbeat must carry seq");
            sidecar.send(obj("v", 1, "type", "run.cancel", "id", "cancel-t23", "runId", runId));
            sidecar.awaitTerminal(runId, 10000);
            assertSeqMonotonic(sidecar, runId);
            ensureIdle(sidecar, 8000);
            sidecar.gracefulClose();
        }
    }

    static void testKillRestart() throws Exception {
        Sidecar first = Sidecar.start("t24a", Map.of());
        first.handshake();
        String runId = "run-t24";
        first.send(runStart("r-t24", runId, "kill", 20000, "slow_text"));
        first.await(m -> runId.equals(m.get("runId")) && "text.delta".equals(str(m, "type")), 10000, "delta");
        first.kill();
        check(!first.process.isAlive(), "sidecar must be dead after kill");
        try (Sidecar second = Sidecar.start("t24b", Map.of())) {
            second.handshake();
            String runId2 = "run-t24b";
            second.send(runStart("r-t24b", runId2, "restarted", 10000, "simple"));
            checkEq("terminal", "run.completed", str(second.awaitTerminal(runId2, 15000), "type"));
            second.gracefulClose();
        }
        METRICS.put("killRestart", "PASS");
    }

    static void testShutdown() throws Exception {
        Sidecar sidecar = Sidecar.start("t25", Map.of());
        sidecar.handshake();
        long started = System.nanoTime();
        sidecar.send(obj("v", 1, "type", "shutdown"));
        int exit = sidecar.waitExit(5000);
        METRICS.put("shutdownMs", roundMs((System.nanoTime() - started) / 1_000_000.0));
        checkEq("exitCode", 0, exit);
        check(!sidecar.process.isAlive(), "process must be gone");
    }

    static void testLateToolCallFault() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t26", Map.of("PI_SIDECAR_FAULT_LATE_TOOL_CALL", "1"))) {
            sidecar.handshake();
            String runId = "run-t26";
            sidecar.send(runStart("r-t26", runId, "fault late call", 10000, "simple"));
            Map<String, Object> terminal = sidecar.awaitTerminal(runId, 15000);
            checkEq("terminal", "run.completed", str(terminal, "type"));
            long terminalSeq = num(terminal, "seq");
            Map<String, Object> lateCall = sidecar.await(m -> "tool.call".equals(str(m, "type")) && runId.equals(m.get("runId")) && num(m, "seq") > terminalSeq, 5000, "injected late tool.call");
            checkEq("injectedFault", true, bool(lateCall, "injectedFault"));
            METRICS.put("javaRejectedLateToolCall", true);
            sidecar.sendToolResult(str(lateCall, "callId"), false, null, "CANCELLED", "run already completed; Java rejected late tool.call");
            Map<String, Object> error = sidecar.await(m -> "error".equals(str(m, "type")), 5000, "sidecar error for late result");
            check(List.of("NO_ACTIVE_RUN", "UNKNOWN_CALL_ID", "LATE_TOOL_RESULT").contains(str(error, "code")), "unexpected error code: " + str(error, "code"));
            sidecar.gracefulClose();
        }
    }

    static void testJavaValidatorFault() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t27", Map.of("PI_SIDECAR_FAULT_UNSAFE_ARGS", "1"))) {
            sidecar.handshake();
            String runId = "run-t27";
            sidecar.send(runStart("r-t27", runId, "fault unsafe args", 15000, "echo"));
            final boolean[] javaRejected = {false};
            Map<String, Object> terminal = driveRun(sidecar, runId, (s, call) -> {
                String name = str(call, "name");
                Map<String, Object> args = map(call, "args");
                String violation = validateToolCall(name, args);
                check(violation != null, "Java validator must reject fault-injected unsafe args: " + Json.write(args));
                checkEq("violation", "FORBIDDEN", violation);
                javaRejected[0] = true;
                s.sendToolResult(str(call, "callId"), false, null, "FORBIDDEN", "Java validator rejected unsafe arguments");
            });
            check(javaRejected[0], "expected Java validator rejection");
            checkEq("terminal", "run.completed", str(terminal, "type"));
            List<Map<String, Object>> rejected = sidecar.messagesFor(runId, "tool.rejected");
            check(!rejected.isEmpty(), "sidecar should surface tool rejection to model");
            checkEq("reason", "FORBIDDEN", str(rejected.get(0), "reason"));
            METRICS.put("javaRejectedUnsafeArgs", true);
            sidecar.gracefulClose();
        }
    }

    static void testIsolation() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t28", Map.of())) {
            sidecar.handshake();
            String runId = "run-t28";
            sidecar.send(runStart("r-t28", runId, "isolation", 10000, "simple"));
            sidecar.awaitTerminal(runId, RUN_TIMEOUT_MS);
            sidecar.gracefulClose();
        }
        List<String> sandboxEntries = listRelative(homeSandbox);
        METRICS.put("sandboxHomeEntries", sandboxEntries);
        for (String entry : sandboxEntries) {
            check(!entry.startsWith(".pi"), "sidecar must not create ~/.pi under isolated home: " + entry);
            check(!entry.contains("settings.json") && !entry.contains("auth.json") && !entry.contains("models.json"), "sidecar must not create Pi config files: " + entry);
        }
        List<String> agentEntries = listRelative(agentHome);
        METRICS.put("agentHomeEntries", agentEntries);
        for (String entry : agentEntries) {
            check(!entry.contains("sessions"), "sidecar must not persist sessions: " + entry);
        }
        Path realPi = Paths.get(System.getProperty("user.home", "."), ".pi");
        METRICS.put("realUserPiDirExists", Files.exists(realPi));
        METRICS.put("homeSandbox", homeSandbox.toString());
    }

    static void testColdStart() throws Exception {
        List<Double> samples = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            long started = System.nanoTime();
            Sidecar sidecar = Sidecar.start("cold-" + i, Map.of());
            try {
                sidecar.handshake();
                double elapsed = (System.nanoTime() - started) / 1_000_000.0;
                samples.add(elapsed);
                METRICS.put("coldStartRun" + (i + 1) + "Ms", roundMs(elapsed));
            } finally {
                sidecar.gracefulClose();
            }
        }
        METRICS.put("coldStartSamplesMs", samples);
        METRICS.put("coldStartP50Ms", roundMs(percentile(samples, 50)));
        METRICS.put("coldStartP95Ms", roundMs(percentile(samples, 95)));
        METRICS.put("coldStartMinMs", roundMs(percentile(samples, 0)));
        METRICS.put("coldStartMaxMs", roundMs(percentile(samples, 100)));
        check(percentile(samples, 95) <= 3000, "cold start P95 > 3000ms: " + percentile(samples, 95));
    }

    static void testToolLatency() throws Exception {
        try (Sidecar sidecar = Sidecar.start("t30", Map.of())) {
            sidecar.handshake();
            String runId = "run-t30";
            List<Object> script = new ArrayList<>();
            int calls = 22;
            for (int i = 0; i < calls; i++) {
                script.add(obj("kind", "tool", "name", "echo", "args", obj("text", "latency-" + i), "id", "tc-lat-" + i));
            }
            script.add(obj("kind", "text", "text", "latency done"));
            Map<String, Object> request = obj("v", 1, "type", "run.start", "id", "r-t30", "runId", runId,
                    "userText", "latency", "budget", obj("deadlineMs", 30000, "maxTurns", 24, "maxToolCalls", 32),
                    "options", obj("script", script));
            sidecar.send(request);
            List<Double> javaHandlerMs = new ArrayList<>();
            Map<String, Object> terminal = driveRun(sidecar, runId, (s, call) -> {
                long received = System.nanoTime();
                Map<String, Object> args = map(call, "args");
                s.sendToolResult(str(call, "callId"), true, echoResult(str(args, "text")), null, null);
                javaHandlerMs.add((System.nanoTime() - received) / 1_000_000.0);
            });
            checkEq("terminal", "run.completed", str(terminal, "type"));
            checkEq("tool.call samples", (long) calls, (long) sidecar.messagesFor(runId, "tool.call").size());
            List<Double> sidecarMs = new ArrayList<>();
            List<Map<String, Object>> metricSnapshot;
            synchronized (sidecar.metrics) {
                metricSnapshot = new ArrayList<>(sidecar.metrics);
            }
            for (Map<String, Object> metric : metricSnapshot) {
                if ("tool_roundtrip".equals(str(metric, "metric")) && runId.equals(str(metric, "runId"))) {
                    sidecarMs.add(((Number) metric.get("ms")).doubleValue());
                }
            }
            check(sidecarMs.size() >= 20, "expected >=20 sidecar tool round-trip samples, got " + sidecarMs.size());
            METRICS.put("toolRoundtripSamples", sidecarMs.size());
            METRICS.put("toolRoundtripP50Ms", roundMs(percentile(sidecarMs, 50)));
            METRICS.put("toolRoundtripP95Ms", roundMs(percentile(sidecarMs, 95)));
            METRICS.put("toolRoundtripMinMs", roundMs(percentile(sidecarMs, 0)));
            METRICS.put("toolRoundtripMaxMs", roundMs(percentile(sidecarMs, 100)));
            METRICS.put("javaToolHandlerP50Ms", roundMs(percentile(javaHandlerMs, 50)));
            METRICS.put("javaToolHandlerP95Ms", roundMs(percentile(javaHandlerMs, 95)));
            check(percentile(sidecarMs, 95) <= 300, "local tool P95 > 300ms: " + percentile(sidecarMs, 95));
            sidecar.gracefulClose();
        }
    }

    interface ToolHandler { void onToolCall(Sidecar sidecar, Map<String, Object> call) throws Exception; }

    static Map<String, Object> driveRun(Sidecar sidecar, String runId, ToolHandler handler) throws Exception {
        long deadline = System.currentTimeMillis() + RUN_TIMEOUT_MS * 2;
        while (true) {
            long remaining = deadline - System.currentTimeMillis();
            check(remaining > 0, "driveRun timeout for " + runId);
            Map<String, Object> message = sidecar.await(m -> runId.equals(m.get("runId")) && ("tool.call".equals(str(m, "type")) || isTerminal(m)), remaining, "tool.call or terminal");
            if ("tool.call".equals(str(message, "type"))) {
                handler.onToolCall(sidecar, message);
            } else {
                return message;
            }
        }
    }

    static Map<String, Object> runStart(String requestId, String runId, String userText, int deadlineMs, String scriptName) {
        return obj("v", 1, "type", "run.start", "id", requestId, "runId", runId, "userText", userText,
                "budget", obj("deadlineMs", deadlineMs, "maxTurns", 6, "maxToolCalls", 8),
                "options", obj("script", scriptName));
    }

    static void ensureIdle(Sidecar sidecar, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        int attempt = 0;
        while (System.currentTimeMillis() < deadline) {
            attempt++;
            String runId = "idle-" + System.nanoTime();
            sidecar.send(runStart("idle-req-" + attempt, runId, "idle check", 5000, "simple"));
            Map<String, Object> message = sidecar.await(m -> {
                String type = str(m, "type");
                if ("error".equals(type) && "RUN_ALREADY_ACTIVE".equals(str(m, "code"))) return true;
                return runId.equals(m.get("runId")) && isTerminal(m);
            }, 4000, "idle check");
            if ("run.completed".equals(str(message, "type"))) return;
            Thread.sleep(120);
        }
        throw new AssertionError("sidecar did not become idle within " + timeoutMs + "ms");
    }

    static boolean isTerminal(Map<String, Object> message) {
        String type = str(message, "type");
        return "run.completed".equals(type) || "run.error".equals(type) || "run.cancelled".equals(type);
    }

    static void assertSeqMonotonic(Sidecar sidecar, String runId) {
        long previous = 0;
        for (Map<String, Object> message : sidecar.messagesFor(runId)) {
            Object seq = message.get("seq");
            check(seq instanceof Number, "run message without numeric seq: " + Json.write(message));
            long value = ((Number) seq).longValue();
            check(value > previous, "seq not strictly increasing for " + runId + ": " + value + " after " + previous);
            previous = value;
        }
    }

    static void assertAllProtocolV(Sidecar sidecar) {
        synchronized (sidecar.messages) {
            for (Map<String, Object> message : sidecar.messages) {
                checkEq("message.v", (long) PROTOCOL_VERSION, num(message, "v"));
            }
        }
    }

    static String validateToolCall(String name, Map<String, Object> args) {
        if ("echo".equals(name)) {
            for (String key : args.keySet()) {
                if (!"text".equals(key)) return "FORBIDDEN";
            }
            Object text = args.get("text");
            if (!(text instanceof String s) || s.isEmpty() || s.length() > 2000) return "INVALID_ARGUMENT";
            return null;
        }
        if ("query_training_history".equals(name)) {
            for (String key : args.keySet()) {
                if (!List.of("exerciseId", "from", "to", "cursor", "limit").contains(key)) return "FORBIDDEN";
            }
            Object from = args.get("from");
            Object to = args.get("to");
            if (!(from instanceof String fs) || !isIsoDate(fs)) return "INVALID_ARGUMENT";
            if (!(to instanceof String ts) || !isIsoDate(ts)) return "INVALID_ARGUMENT";
            if (fs.compareTo(ts) > 0) return "INVALID_ARGUMENT";
            Object exercise = args.get("exerciseId");
            if (exercise != null) {
                if (!(exercise instanceof String id) || id.isEmpty() || id.length() > 64 || !id.matches("[a-z0-9-]+")) return "INVALID_ARGUMENT";
            }
            Object limit = args.get("limit");
            if (limit != null) {
                if (!(limit instanceof Number n) || n.longValue() < 1 || n.longValue() > 200) return "INVALID_ARGUMENT";
            }
            return null;
        }
        return "FORBIDDEN";
    }

    static boolean isIsoDate(String value) {
        if (value.length() != 10) return false;
        for (int i = 0; i < 10; i++) {
            char c = value.charAt(i);
            if (i == 4 || i == 7) { if (c != '-') return false; }
            else if (c < '0' || c > '9') return false;
        }
        return true;
    }

    static Map<String, Object> echoResult(String text) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("echo", text);
        result.put("length", text.length());
        result.put("synthetic", true);
        result.put("source", "poc-java-probe-fixture");
        return result;
    }

    static final Object[][] FIXTURE_ROWS = {
            { "syn-sess-1001", "ex-bench", "2026-11-02" },
            { "syn-sess-1002", "ex-bench", "2026-11-09" },
            { "syn-sess-1003", "ex-bench", "2026-11-16" },
            { "syn-sess-1004", "ex-bench", "2026-11-24" },
            { "syn-sess-2001", "ex-squat", "2026-11-06" },
            { "syn-sess-2002", "ex-squat", "2026-11-20" },
    };

    static Map<String, Object> fixtureHistory(Map<String, Object> args) {
        String exerciseId = args.get("exerciseId") instanceof String s ? s : null;
        String from = str(args, "from");
        String to = str(args, "to");
        int limit = args.get("limit") instanceof Number n ? n.intValue() : 50;
        List<Map<String, Object>> items = new ArrayList<>();
        for (Object[] row : FIXTURE_ROWS) {
            String id = (String) row[1];
            String date = (String) row[2];
            if (exerciseId != null && !exerciseId.equals(id)) continue;
            if (date.compareTo(from) < 0 || date.compareTo(to) > 0) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sessionId", row[0]);
            item.put("exerciseId", id);
            item.put("exerciseName", "ex-bench".equals(id) ? "Barbell Bench Press" : "Back Squat");
            item.put("date", date);
            item.put("sets", List.of(obj("weightKg", 60, "reps", 8, "rpe", 8)));
            item.put("sourceRef", "fixture:" + id + ":" + date);
            items.add(item);
        }
        List<Map<String, Object>> page = items.size() > limit ? items.subList(0, limit) : items;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", page);
        result.put("nextCursor", items.size() > limit ? "offset-" + limit : null);
        result.put("dataQuality", items.size() >= 2 ? "OK" : "INSUFFICIENT_DATA");
        result.put("synthetic", true);
        result.put("asOf", "2026-11-29");
        result.put("algorithmVersion", "poc-fixture-v1");
        result.put("truncation", obj("truncated", items.size() > limit, "limit", limit, "totalMatched", items.size()));
        return result;
    }

    static final class Sidecar implements AutoCloseable {
        final Process process;
        final BufferedWriter stdin;
        final List<Map<String, Object>> messages = Collections.synchronizedList(new ArrayList<>());
        final List<Map<String, Object>> metrics = Collections.synchronizedList(new ArrayList<>());
        final List<String> stderrLines = Collections.synchronizedList(new ArrayList<>());
        final String label;
        int cursor = 0;

        private Sidecar(Process process, String label) throws IOException {
            this.process = process;
            this.label = label;
            this.stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            Thread out = new Thread(this::readMessages, "sidecar-out-" + label);
            out.setDaemon(true);
            out.start();
            Thread err = new Thread(this::readStderr, "sidecar-err-" + label);
            err.setDaemon(true);
            err.start();
        }

        static Sidecar start(String label, Map<String, String> extraEnv) throws IOException {
            List<String> command = List.of(nodePath, root.resolve("dist").resolve("main.js").toString());
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(workDir.toFile());
            Map<String, String> env = builder.environment();
            env.clear();
            env.putAll(baseEnv(extraEnv));
            Process process = builder.start();
            return new Sidecar(process, label);
        }

        Map<String, Object> handshake() throws Exception {
            Map<String, Object> hello = obj("v", 1, "type", "hello", "id", "h-" + label + "-1", "protocolVersion", 1,
                    "client", obj("name", "fitnessanalyzer-java-probe", "version", "0.1.0"));
            send(hello);
            return await(m -> "ready".equals(str(m, "type")), HANDSHAKE_TIMEOUT_MS, "ready");
        }

        void send(Map<String, Object> message) throws IOException {
            sendRaw(Json.write(message));
        }

        void sendRaw(String line) throws IOException {
            synchronized (stdin) {
                stdin.write(line);
                stdin.write("\n");
                stdin.flush();
            }
        }

        void sendToolResult(String callId, boolean ok, Object data, String code, String message) throws IOException {
            Map<String, Object> payload = obj("v", 1, "type", "tool.result", "callId", callId, "ok", ok);
            if (ok) {
                payload.put("data", data);
            } else {
                payload.put("code", code == null ? "INTERNAL" : code);
                payload.put("message", message == null ? "" : message);
            }
            send(payload);
        }

        Map<String, Object> await(Predicate<Map<String, Object>> predicate, long timeoutMs, String what) throws Exception {
            long deadline = System.currentTimeMillis() + timeoutMs;
            synchronized (messages) {
                while (true) {
                    for (int i = cursor; i < messages.size(); i++) {
                        Map<String, Object> message = messages.get(i);
                        if (predicate.test(message)) {
                            cursor = i + 1;
                            return message;
                        }
                    }
                    long remaining = deadline - System.currentTimeMillis();
                    if (remaining <= 0) {
                        throw new AssertionError("timeout waiting for " + what + " (" + timeoutMs + "ms); recent=" + recentTypes());
                    }
                    if (!process.isAlive() && cursor >= messages.size()) {
                        throw new AssertionError("sidecar exited (code=" + process.exitValue() + ") while waiting for " + what + "; recent=" + recentTypes());
                    }
                    messages.wait(Math.min(remaining, 100));
                }
            }
        }

        Map<String, Object> awaitTerminal(String runId, long timeoutMs) throws Exception {
            return await(m -> runId.equals(m.get("runId")) && isTerminal(m), timeoutMs, "terminal for " + runId);
        }

        List<Map<String, Object>> messagesFor(String runId) {
            synchronized (messages) {
                return messages.stream().filter(m -> runId.equals(m.get("runId"))).collect(Collectors.toList());
            }
        }

        List<Map<String, Object>> messagesFor(String runId, String type) {
            synchronized (messages) {
                return messages.stream().filter(m -> runId.equals(m.get("runId")) && type.equals(str(m, "type"))).collect(Collectors.toList());
            }
        }

        String recentTypes() {
            synchronized (messages) {
                return messages.stream().skip(Math.max(0, messages.size() - 10))
                        .map(m -> str(m, "type") + (m.get("runId") == null ? "" : "(" + str(m, "runId") + ")") + (m.get("code") == null ? "" : "[" + str(m, "code") + "]"))
                        .collect(Collectors.joining(", "));
            }
        }

        private void readMessages() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) continue;
                    try {
                        Object parsed = Json.parse(line);
                        if (parsed instanceof Map<?, ?> raw) {
                            Map<String, Object> message = castMap(raw);
                            synchronized (messages) {
                                messages.add(message);
                                messages.notifyAll();
                            }
                        }
                    } catch (Exception parseError) {
                        synchronized (messages) {
                            messages.add(obj("type", "__unparsed__", "raw", line.length() > 300 ? line.substring(0, 300) : line));
                            messages.notifyAll();
                        }
                    }
                }
            } catch (IOException ignored) {
            }
        }

        private void readStderr() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (stderrLines.size() < 4000) stderrLines.add(line);
                    if (line.startsWith("{")) {
                        try {
                            Object parsed = Json.parse(line);
                            if (parsed instanceof Map<?, ?> raw) {
                                Map<String, Object> entry = castMap(raw);
                                if (entry.containsKey("metric")) metrics.add(entry);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (IOException ignored) {
            }
        }

        int waitExit(long timeoutMs) throws InterruptedException {
            boolean exited = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            return exited ? process.exitValue() : -999;
        }

        void gracefulClose() throws Exception {
            if (!process.isAlive()) return;
            try {
                send(obj("v", 1, "type", "shutdown"));
            } catch (IOException ignored) {
            }
            int code = waitExit(5000);
            if (code == -999) {
                process.destroyForcibly();
                process.waitFor(3, TimeUnit.SECONDS);
                throw new AssertionError("sidecar did not exit after shutdown; stderr=" + tailStderr());
            }
            if (code != 0) {
                throw new AssertionError("sidecar exit code " + code + " after shutdown; stderr=" + tailStderr());
            }
        }

        void kill() {
            process.destroyForcibly();
            try {
                process.waitFor(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        String tailStderr() {
            synchronized (stderrLines) {
                int from = Math.max(0, stderrLines.size() - 8);
                return String.join(" | ", stderrLines.subList(from, stderrLines.size()));
            }
        }

        @Override
        public void close() {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    static Map<String, String> baseEnv(Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("SystemRoot", System.getenv().getOrDefault("SystemRoot", "C:\\Windows"));
        env.put("SystemDrive", System.getenv().getOrDefault("SystemDrive", "C:"));
        env.put("windir", System.getenv().getOrDefault("windir", "C:\\Windows"));
        env.put("TEMP", workDir.toString());
        env.put("TMP", workDir.toString());
        env.put("HOME", homeSandbox.toString());
        env.put("USERPROFILE", homeSandbox.toString());
        env.put("PI_SIDECAR_WORKDIR", workDir.toString());
        env.put("PI_SIDECAR_AGENT_DIR", agentHome.toString());
        env.put("PI_SIDECAR_HEARTBEAT_MS", "250");
        env.putAll(extra);
        return env;
    }

    static final class Json {
        static Object parse(String text) {
            Parser parser = new Parser(text);
            Object value = parser.parseValue();
            parser.skipWhitespace();
            if (!parser.atEnd()) throw new IllegalArgumentException("trailing JSON data at " + parser.position());
            return value;
        }

        static String write(Object value) {
            StringBuilder builder = new StringBuilder();
            writeValue(builder, value);
            return builder.toString();
        }

        static void writeValue(StringBuilder builder, Object value) {
            if (value == null) {
                builder.append("null");
            } else if (value instanceof String text) {
                writeString(builder, text);
            } else if (value instanceof Boolean flag) {
                builder.append(flag ? "true" : "false");
            } else if (value instanceof Number number) {
                if (number instanceof Double || number instanceof Float) {
                    double d = number.doubleValue();
                    if (d == Math.rint(d) && !Double.isInfinite(d) && Math.abs(d) < 9.0e15) {
                        builder.append((long) d);
                    } else {
                        builder.append(d);
                    }
                } else {
                    builder.append(number.longValue());
                }
            } else if (value instanceof Map<?, ?> map) {
                builder.append('{');
                boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!first) builder.append(',');
                    first = false;
                    writeString(builder, String.valueOf(entry.getKey()));
                    builder.append(':');
                    writeValue(builder, entry.getValue());
                }
                builder.append('}');
            } else if (value instanceof List<?> list) {
                builder.append('[');
                boolean first = true;
                for (Object item : list) {
                    if (!first) builder.append(',');
                    first = false;
                    writeValue(builder, item);
                }
                builder.append(']');
            } else {
                throw new IllegalArgumentException("unsupported JSON value: " + value.getClass());
            }
        }

        static void writeString(StringBuilder builder, String text) {
            builder.append('"');
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                switch (c) {
                    case '"' -> builder.append("\\\"");
                    case '\\' -> builder.append("\\\\");
                    case '\n' -> builder.append("\\n");
                    case '\r' -> builder.append("\\r");
                    case '\t' -> builder.append("\\t");
                    case '\b' -> builder.append("\\b");
                    case '\f' -> builder.append("\\f");
                    default -> {
                        if (c < 0x20) {
                            builder.append(String.format("\\u%04x", (int) c));
                        } else {
                            builder.append(c);
                        }
                    }
                }
            }
            builder.append('"');
        }

        static final class Parser {
            private final String text;
            private int index;

            Parser(String text) {
                this.text = text;
            }

            Object parseValue() {
                skipWhitespace();
                if (atEnd()) throw new IllegalArgumentException("unexpected end of JSON");
                char c = text.charAt(index);
                switch (c) {
                    case '{': return parseObject();
                    case '[': return parseArray();
                    case '"': return parseString();
                    case 't': expect("true"); return Boolean.TRUE;
                    case 'f': expect("false"); return Boolean.FALSE;
                    case 'n': expect("null"); return null;
                    default: return parseNumber();
                }
            }

            Map<String, Object> parseObject() {
                Map<String, Object> result = new LinkedHashMap<>();
                index++;
                skipWhitespace();
                if (!atEnd() && text.charAt(index) == '}') { index++; return result; }
                while (true) {
                    skipWhitespace();
                    String key = parseString();
                    skipWhitespace();
                    if (atEnd() || text.charAt(index) != ':') throw new IllegalArgumentException("expected ':' at " + index);
                    index++;
                    result.put(key, parseValue());
                    skipWhitespace();
                    if (atEnd()) throw new IllegalArgumentException("unterminated object");
                    char c = text.charAt(index);
                    if (c == ',') { index++; continue; }
                    if (c == '}') { index++; return result; }
                    throw new IllegalArgumentException("expected ',' or '}' at " + index);
                }
            }

            List<Object> parseArray() {
                List<Object> result = new ArrayList<>();
                index++;
                skipWhitespace();
                if (!atEnd() && text.charAt(index) == ']') { index++; return result; }
                while (true) {
                    result.add(parseValue());
                    skipWhitespace();
                    if (atEnd()) throw new IllegalArgumentException("unterminated array");
                    char c = text.charAt(index);
                    if (c == ',') { index++; continue; }
                    if (c == ']') { index++; return result; }
                    throw new IllegalArgumentException("expected ',' or ']' at " + index);
                }
            }

            String parseString() {
                if (atEnd() || text.charAt(index) != '"') throw new IllegalArgumentException("expected string at " + index);
                index++;
                StringBuilder builder = new StringBuilder();
                while (index < text.length()) {
                    char c = text.charAt(index++);
                    if (c == '"') return builder.toString();
                    if (c != '\\') { builder.append(c); continue; }
                    if (index >= text.length()) throw new IllegalArgumentException("bad escape");
                    char escape = text.charAt(index++);
                    switch (escape) {
                        case '"' -> builder.append('"');
                        case '\\' -> builder.append('\\');
                        case '/' -> builder.append('/');
                        case 'b' -> builder.append('\b');
                        case 'f' -> builder.append('\f');
                        case 'n' -> builder.append('\n');
                        case 'r' -> builder.append('\r');
                        case 't' -> builder.append('\t');
                        case 'u' -> {
                            if (index + 4 > text.length()) throw new IllegalArgumentException("bad unicode escape");
                            builder.append((char) Integer.parseInt(text.substring(index, index + 4), 16));
                            index += 4;
                        }
                        default -> throw new IllegalArgumentException("bad escape backslash " + escape);
                    }
                }
                throw new IllegalArgumentException("unterminated string");
            }

            Object parseNumber() {
                int start = index;
                if (!atEnd() && (text.charAt(index) == '-' || text.charAt(index) == '+')) index++;
                while (!atEnd()) {
                    char c = text.charAt(index);
                    if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '-' || c == '+') index++;
                    else break;
                }
                String raw = text.substring(start, index);
                if (raw.isEmpty()) throw new IllegalArgumentException("invalid number at " + start);
                if (raw.contains(".") || raw.contains("e") || raw.contains("E")) return Double.parseDouble(raw);
                return Long.parseLong(raw);
            }

            void skipWhitespace() {
                while (!atEnd()) {
                    char c = text.charAt(index);
                    if (c == ' ' || c == '\n' || c == '\r' || c == '\t') index++;
                    else break;
                }
            }

            boolean atEnd() {
                return index >= text.length();
            }

            int position() {
                return index;
            }

            void expect(String literal) {
                if (index + literal.length() > text.length() || !text.startsWith(literal, index)) {
                    throw new IllegalArgumentException("expected " + literal + " at " + index);
                }
                index += literal.length();
            }
        }
    }

    static Map<String, Object> obj(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }

    static Map<String, Object> castMap(Map<?, ?> raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) result.put(String.valueOf(entry.getKey()), entry.getValue());
        return result;
    }

    static Map<String, Object> map(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        if (value instanceof Map<?, ?> raw) return castMap(raw);
        throw new AssertionError("expected object at " + key + " in " + truncateJson(parent));
    }

    static List<Object> list(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        if (value instanceof List<?> raw) return new ArrayList<>(raw);
        throw new AssertionError("expected array at " + key);
    }

    static String str(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        if (value instanceof String text) return text;
        throw new AssertionError("expected string at " + key + " in " + truncateJson(parent));
    }

    static long num(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        if (value instanceof Number number) return number.longValue();
        throw new AssertionError("expected number at " + key + " in " + truncateJson(parent));
    }

    static boolean bool(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        if (value instanceof Boolean flag) return flag;
        throw new AssertionError("expected boolean at " + key);
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void checkEq(String label, Object expected, Object actual) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(label + ": expected " + expected + " but was " + actual);
        }
    }

    static void checkListEquals(String label, List<Object> actual, List<String> expected) {
        List<String> actualStrings = actual.stream().map(String::valueOf).collect(Collectors.toList());
        if (!actualStrings.equals(expected)) {
            throw new AssertionError(label + ": expected " + expected + " but was " + actualStrings);
        }
    }

    static List<String> listRelative(Path dir) throws IOException {
        List<String> result = new ArrayList<>();
        if (!Files.exists(dir)) return result;
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.filter(path -> !path.equals(dir)).forEach(path -> result.add(dir.relativize(path).toString()));
        }
        result.sort(String::compareTo);
        return result;
    }

    static double percentile(List<Double> values, double percent) {
        if (values.isEmpty()) return 0;
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        if (percent <= 0) return sorted.get(0);
        if (percent >= 100) return sorted.get(sorted.size() - 1);
        int index = (int) Math.ceil(percent / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, index)));
    }

    static String capture(List<String> command) throws Exception {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor(10, TimeUnit.SECONDS);
        return output;
    }

    static double ms(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000.0;
    }

    static double roundMs(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    static String fmt(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    static String truncateJson(Map<String, Object> value) {
        String encoded = Json.write(value);
        return encoded.length() <= 600 ? encoded : encoded.substring(0, 600) + "...";
    }

    static void printMatrix(Map<String, Object> summary) {
        System.out.println();
        System.out.println("=== PASS/FAIL matrix ===");
        System.out.printf(Locale.ROOT, "%-4s %-6s %10s  %s%n", "ID", "STATUS", "MS", "NAME / DETAIL");
        for (Map<String, Object> row : RESULTS) {
            String detail = Boolean.TRUE.equals(row.get("pass")) ? "" : "  => " + row.get("detail");
            System.out.printf(Locale.ROOT, "%-4s %-6s %10s  %s%s%n", row.get("id"), row.get("status"), row.get("durationMs"), row.get("name"), detail);
        }
        System.out.println();
        System.out.println("SUMMARY: " + summary.get("pass") + "/" + summary.get("total") + " passed, " + summary.get("fail") + " failed, total " + summary.get("durationMs") + " ms");
        System.out.println("METRICS: " + Json.write(METRICS));
    }

    static String renderMarkdown(Map<String, Object> report) {
        StringBuilder builder = new StringBuilder();
        builder.append("# Pi Sidecar Probe - PASS/FAIL matrix\n\n");
        builder.append("Generated: ").append(report.get("generatedAt")).append("\n\n");
        builder.append("## Environment\n\n");
        Map<String, Object> environment = map(report, "environment");
        for (Map.Entry<String, Object> entry : environment.entrySet()) {
            builder.append("- ").append(entry.getKey()).append(": ").append(entry.getValue()).append("\n");
        }
        builder.append("\n## Tests\n\n");
        builder.append("| ID | Status | Duration (ms) | Name | Detail |\n|---|---|---|---|---|\n");
        for (Map<String, Object> row : RESULTS) {
            builder.append("| ").append(row.get("id")).append(" | ").append(row.get("status")).append(" | ")
                    .append(row.get("durationMs")).append(" | ").append(row.get("name")).append(" | ")
                    .append(String.valueOf(row.get("detail")).replace("|", "\\|")).append(" |\n");
        }
        Map<String, Object> summary = map(report, "summary");
        builder.append("\nPassed ").append(summary.get("pass")).append("/").append(summary.get("total"))
                .append(", failed ").append(summary.get("fail")).append(".\n\n");
        builder.append("## Metrics\n\n~~~json\n").append(Json.write(METRICS)).append("\n~~~\n");
        return builder.toString();
    }
}
