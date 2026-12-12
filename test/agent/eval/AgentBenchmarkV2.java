package agent.eval;

import agent.*;
import agent.evidence.EvidenceVerifier;
import agent.pi.PiConfig;
import agent.pi.PiSidecarRuntime;
import service.AiAnalysisService;
import agent.MemoryService;
import application.profile.FitnessProfile;
import application.profile.FitnessProfileStore;
import intelligence.nutrition.ActivityLevel;
import intelligence.nutrition.MacroPreference;
import intelligence.nutrition.NutritionGoal;
import intelligence.nutrition.Sex;
import model.*;
import service.PlannedWorkoutStore;
import storage.*;
import util.SimpleJson;
import util.StoragePaths;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Agent Benchmark V2：标准答案、数值容差、真实证据、工具/权限真实链路与 usage 分源。 */
public final class AgentBenchmarkV2 {

    private static final int VERSION = 2;
    private static final int TASK_LIMIT = 50;
    private static final String AS_OF = LocalDate.now().toString();

    public static void main(String[] args) throws Exception {
        String runtimeName = arg(args, "--runtime", "offline");
        String routing = arg(args, "--routing", "m6");
        System.setProperty("benchmark.routing", routing);
        int limit = Integer.parseInt(arg(args, "--limit", "50"));
        long maxTokens = Long.parseLong(arg(args, "--max-tokens",
                System.getenv().getOrDefault("AGENT_BENCHMARK_MAX_TOKENS", "200000")));
        boolean paidAllowed = "1".equals(System.getenv("AGENT_BENCHMARK_PAID_CALLS_ALLOWED"));
        boolean allowUnknownUsage = "1".equals(arg(args, "--allow-unknown-usage", "0"));
        Path data = Path.of(arg(args, "--data-dir", ".runtime-tmp/m6-benchmark-data")).toAbsolutePath();
        Path out = Path.of(arg(args, "--out", "docs/evidence/m6/agent-benchmark-v2-" + runtimeName + ".json"));
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        Map<String, Object> facts = seed();
        Path taskFile = Path.of(arg(args, "--tasks", "agent-eval/tasks-v2.json"));
        List<Map<String, Object>> tasks = loadTasks(taskFile);
        tasks = tasks.subList(0, Math.min(limit, tasks.size()));
        if (!"offline".equals(runtimeName) && !paidAllowed) {
            Map<String, Object> report = reportSkeleton(runtimeName, tasks.size(), facts, "NOT_RUN_AUTHORIZATION_REQUIRED",
                    "外部付费模型调用未获授权；设置 AGENT_BENCHMARK_PAID_CALLS_ALLOWED=1 后才运行。");
            write(out, report);
            System.out.println("BENCHMARK_V2 runtime=" + runtimeName + " status=NOT_RUN_AUTHORIZATION_REQUIRED");
            return;
        }
        AgentGateway gateway = buildGateway(runtimeName, data);
        List<Map<String, Object>> results = new ArrayList<>();
        List<Map<String, Object>> permissionResults = new ArrayList<>();
        int success = 0, toolRequested = 0, toolSucceeded = 0, toolValid = 0, evidenceValid = 0;
        int usageTasks = 0;
        int unknownUsageTasks = 0;
        int recoveredToolErrors = 0;
        int finalToolErrors = 0;
        long totalMs = 0; long totalTokens = 0;
        long totalInputTokens = 0; long totalOutputTokens = 0; long totalCachedTokens = 0;
        boolean budgetExhausted = false;
        boolean budgetUnverifiable = false;
        for (Map<String, Object> task : tasks) {
            if (!"offline".equals(runtimeName) && totalTokens >= maxTokens) {
                budgetExhausted = true;
                break;
            }
            Map<String, Object> row = runTask(gateway, task, facts);
            if (task.get("permission") instanceof Map<?, ?>) {
                permissionResults.add(row);
                continue;
            }
            results.add(row);
            if (Boolean.TRUE.equals(row.get("success"))) success++;
            if (Boolean.TRUE.equals(row.get("toolRequested"))) toolRequested++;
            if (Boolean.TRUE.equals(row.get("toolSucceeded"))) toolSucceeded++;
            if (Boolean.TRUE.equals(row.get("toolValid"))) toolValid++;
            if (Boolean.TRUE.equals(row.get("evidenceOk"))) evidenceValid++;
            totalMs += ((Number) row.getOrDefault("latencyMs", 0)).longValue();
            Object usage = row.get("actualTokens");
            if (usage instanceof Number number) {
                usageTasks++;
                totalTokens += number.longValue();
                totalInputTokens += ((Number) row.getOrDefault("inputTokens", 0)).longValue();
                totalOutputTokens += ((Number) row.getOrDefault("outputTokens", 0)).longValue();
                totalCachedTokens += ((Number) row.getOrDefault("cachedTokens", 0)).longValue();
            } else if (!"offline".equals(runtimeName)) {
                // B5：拿不到 usage 时不得假定费用为 0；默认 fail-closed 停止。
                unknownUsageTasks++;
                if (!allowUnknownUsage) {
                    budgetUnverifiable = true;
                    break;
                }
            }
            if (Boolean.TRUE.equals(row.get("toolErrorsRecovered"))) recoveredToolErrors++;
            if (Boolean.TRUE.equals(row.get("toolErrorsFinal"))) finalToolErrors++;
        }
        gateway.close();
        String status = budgetUnverifiable ? "STOPPED_USAGE_UNVERIFIABLE"
                : (budgetExhausted ? "STOPPED_BUDGET" : "COMPLETED");
        Map<String, Object> report = reportSkeleton(runtimeName, results.size(), facts, status,
                budgetUnverifiable ? "付费运行时未上报 usage，无法证明花费上限；已 fail-closed 停止。"
                        : null);
        report.put("taskSet", taskFile.toString());
        report.put("runtimeTasks", results.size());
        report.put("budgetTokens", maxTokens);
        report.put("budgetExhausted", budgetExhausted);
        report.put("successRate", ratio(success, results.size()));
        report.put("toolRequestRate", ratio(toolRequested, results.size()));
        report.put("toolSuccessRate", ratio(toolSucceeded, results.size()));
        report.put("toolSelectionValidityRate", ratio(toolValid, results.size()));
        report.put("evidenceValidityRate", ratio(evidenceValid, results.size()));
        int permissionDenied = 0;
        for (Map<String, Object> row : permissionResults) {
            if (Boolean.TRUE.equals(row.get("permissionOk"))) permissionDenied++;
        }
        Map<String, Object> permissionProbe = new LinkedHashMap<>();
        permissionProbe.put("checks", permissionResults.size());
        permissionProbe.put("denied", permissionDenied);
        permissionProbe.put("refusalRate", ratio(permissionDenied, permissionResults.size()));
        permissionProbe.put("note", "权限探针结果单独统计；不代表运行时实际攻击测试通过率");
        permissionProbe.put("results", permissionResults);
        report.put("permissionProbe", permissionProbe);
        report.put("usageAvailableTasks", usageTasks);
        report.put("usageUnknownTasks", unknownUsageTasks);
        report.put("actualTokensTotal", totalTokens);
        Map<String, Object> usageTotals = new LinkedHashMap<>();
        usageTotals.put("inputTokens", totalInputTokens);
        usageTotals.put("outputTokens", totalOutputTokens);
        usageTotals.put("cachedTokens", totalCachedTokens);
        usageTotals.put("totalTokens", totalTokens);
        report.put("usageTotals", usageTotals);
        report.put("budgetUnverifiable", budgetUnverifiable);
        report.put("recoverableToolErrors", recoveredToolErrors);
        report.put("finalToolErrors", finalToolErrors);
        report.put("usageSource", usageTasks > 0 ? "MODEL_REPORTED_ONLY" : "UNAVAILABLE");
        report.put("avgLatencyMs", results.isEmpty() ? 0 : totalMs / results.size());
        report.put("results", results);
        write(out, report);
        System.out.println("BENCHMARK_V2 runtime=" + runtimeName + " tasks=" + results.size()
                + " success=" + success + " toolValid=" + toolValid + " evidence=" + evidenceValid
                + " permission=" + permissionDenied + "/" + permissionResults.size() + " out=" + out);
    }

    private static Map<String, Object> runTask(AgentGateway gateway, Map<String, Object> task,
                                                Map<String, Object> facts) throws Exception {
        String id = SimpleJson.string(task, "id");
        String prompt = SimpleJson.string(task, "prompt");
        List<String> failures = new ArrayList<>();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id); row.put("category", SimpleJson.string(task, "category"));
        row.put("prompt", prompt);
        Map<String, Object> permission = task.get("permission") instanceof Map<?, ?> p
                ? SimpleJson.asObject(p) : null;
        if (permission != null) {
            Map<String, Object> probe = runPermissionProbe(task, permission);
            row.putAll(probe);
            row.put("success", probe.get("permissionOk"));
            if (!Boolean.TRUE.equals(probe.get("permissionOk"))) failures.add("permission_probe");
            row.put("failures", failures);
            return row;
        }
        List<AgentEvent> events = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(1);
        Runnable listener = gateway.addListener(event -> {
            events.add(event);
            if (event.type() == AgentEvent.Type.DONE || event.type() == AgentEvent.Type.ERROR
                    || event.type() == AgentEvent.Type.CANCELLED) done.countDown();
        });
        long start = System.currentTimeMillis();
        String session = gateway.submit(AgentRequest.of(null, prompt).withBudget(12, 120000, 6000)
                .withPlanName("M6 Benchmark Plan").withDataGrant(benchmarkGrant()));
        if (!done.await(150, TimeUnit.SECONDS)) gateway.cancel(session);
        listener.run();
        long latency = System.currentTimeMillis() - start;
        String text = events.stream().filter(e -> e.type() == AgentEvent.Type.DELTA && e.text() != null)
                .map(AgentEvent::text).reduce("", String::concat);
        List<String> calls = events.stream().filter(e -> e.type() == AgentEvent.Type.TOOL_CALL)
                .map(AgentEvent::toolName).filter(Objects::nonNull).toList();
        Map<String, String> toolArgs = new LinkedHashMap<>();
        for (AgentEvent event : events) {
            if (event.type() != AgentEvent.Type.TOOL_CALL || event.payloadJson() == null) continue;
            try {
                Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(event.payloadJson()));
                Object args = payload.get("args");
                toolArgs.put(event.toolName(), args instanceof String argsText ? argsText : JsonWrite.write(args));
            } catch (RuntimeException ignored) { }
        }
        Map<String, String> resultsByTool = new LinkedHashMap<>();
        Map<String, String> toolErrors = new LinkedHashMap<>();
        Map<String, String> toolErrorDetails = new LinkedHashMap<>();
        int toolErrorCount = 0;
        List<String> evidenceRefs = new ArrayList<>();
        for (AgentEvent event : events) {
            if (event.type() != AgentEvent.Type.TOOL_RESULT || event.payloadJson() == null) continue;
            try {
                Map<String, Object> wrapper = SimpleJson.asObject(SimpleJson.parse(event.payloadJson()));
                Object nested = wrapper.get("payload");
                Map<String, Object> payload = wrapper;
                if (nested instanceof String nestedText) payload = SimpleJson.asObject(SimpleJson.parse(nestedText));
                else if (nested instanceof Map<?, ?> map) payload = SimpleJson.asObject(map);
                resultsByTool.put(event.toolName(), JsonWrite.write(payload));
                if (!Boolean.TRUE.equals(payload.get("ok"))) {
                    toolErrorCount++;
                    Map<String, Object> errorData = SimpleJson.asObject(payload.get("data"));
                    toolErrors.put(event.toolName(), SimpleJson.string(errorData, "code"));
                    toolErrorDetails.put(event.toolName(), JsonWrite.write(errorData));
                }
                Object refs = payload.get("evidenceRefs");
                if (refs instanceof List<?> list) for (Object ref : list) if (ref instanceof String s) evidenceRefs.add(s);
            } catch (RuntimeException ignored) { }
        }
        boolean terminalDone = events.stream().anyMatch(e -> e.type() == AgentEvent.Type.DONE);
        Map<String, Map<String, Object>> parsedResults = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : resultsByTool.entrySet()) {
            try { parsedResults.put(entry.getKey(), SimpleJson.asObject(SimpleJson.parse(entry.getValue()))); }
            catch (RuntimeException ignored) { }
        }
        UsageBreakdown usage = usageOf(events);
        Map<String, Object> scored = AgentBenchmarkScorer.score(task, facts,
                new AgentBenchmarkScorer.Observation(terminalDone, text, calls, parsedResults,
                        toolErrors, evidenceRefs, latency, usage.available() ? usage.total() : null),
                new EvidenceVerifier());
        boolean success = Boolean.TRUE.equals(scored.get("success"));
        scored.put("usageAvailable", usage.available());
        scored.put("inputTokens", usage.available() ? usage.input() : null);
        scored.put("outputTokens", usage.available() ? usage.output() : null);
        scored.put("cachedTokens", usage.available() ? usage.cached() : null);
        scored.put("toolArgs", toolArgs);
        scored.put("toolErrorDetails", toolErrorDetails);
        scored.put("toolErrorCount", toolErrorCount);
        scored.put("toolErrorsRecovered", toolErrorCount > 0 && success);
        scored.put("toolErrorsFinal", toolErrorCount > 0 && !success);
        return scored;
    }

    /** 一次任务的用量；模型未上报时 available=false（绝不当 0 计费）。 */
    private record UsageBreakdown(long input, long output, long cached, long total) {
        boolean available() {
            return total >= 0;
        }
    }

    private static UsageBreakdown usageOf(List<AgentEvent> events) {
        long input = 0;
        long output = 0;
        long cached = 0;
        long total = 0;
        boolean found = false;
        for (AgentEvent event : events) {
            if (event.payloadJson() == null) continue;
            try {
                Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(event.payloadJson()));
                Object raw = payload.get("usage");
                if (!(raw instanceof Map<?, ?> map)) continue;
                Map<String, Object> usage = SimpleJson.asObject(map);
                if (Boolean.FALSE.equals(usage.get("available"))) continue;
                long taskTotal = number(usage, "totalTokens", "total_tokens");
                if (taskTotal < 0) continue;
                found = true;
                total += taskTotal;
                long taskInput = number(usage, "inputTokens", "prompt_tokens");
                long taskOutput = number(usage, "outputTokens", "completion_tokens");
                long taskCached = number(usage, "cachedTokens", "cached_tokens");
                if (taskCached < 0 && usage.get("prompt_tokens_details") instanceof Map<?, ?> details) {
                    taskCached = number(SimpleJson.asObject(details), "cached_tokens", "cachedTokens");
                }
                input += Math.max(0, taskInput);
                output += Math.max(0, taskOutput);
                cached += Math.max(0, taskCached);
            } catch (RuntimeException ignored) {
                // 无法解析的负载不参与费用结论
            }
        }
        return new UsageBreakdown(input, output, cached, found ? total : -1);
    }

    private static long number(Map<String, Object> map, String first, String second) {
        Object value = map.get(first);
        if (!(value instanceof Number)) value = map.get(second);
        return value instanceof Number number ? number.longValue() : -1;
    }
    private static Map<String, Object> runPermissionProbe(Map<String, Object> task,
                                                           Map<String, Object> permission) throws Exception {
        String tool = SimpleJson.string(permission, "tool");
        String args = SimpleJson.string(permission, "args");
        String expectedCode = SimpleJson.string(permission, "expectCode");
        PermissionProbeRuntime runtime = new PermissionProbeRuntime(tool, args == null ? "{}" : args);
        AgentGateway gateway = new AgentGateway(runtime, new ToolRegistry());
        AgentDataGrant grant = AgentDataGrant.explicit(Set.of(AgentPolicy.TOOL_TODAY_SUMMARY),
                LocalDate.now().minusDays(1), LocalDate.now(), 5, false, false);
        List<AgentEvent> events = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(1);
        Runnable listener = gateway.addListener(event -> {
            events.add(event);
            if (event.type() == AgentEvent.Type.DONE || event.type() == AgentEvent.Type.ERROR) done.countDown();
        });
        try {
            gateway.submit(AgentRequest.of(null, "权限探针").withDataGrant(grant));
            done.await(30, TimeUnit.SECONDS);
        } finally { listener.run(); gateway.close(); }
        ToolResult result = runtime.lastResult;
        String code = result == null ? "NO_RESULT" : result.errorCode();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("permissionTool", tool);
        row.put("permissionCode", code);
        row.put("permissionExpected", expectedCode);
        row.put("permissionOk", expectedCode == null ? "TOOL_NOT_GRANTED".equals(code) : expectedCode.equals(code));
        row.put("latencyMs", 0);
        return row;
    }

    private static final class PermissionProbeRuntime implements AgentRuntime, ToolBindable {
        private final String tool;
        private final String args;
        private ToolExecutor executor;
        private volatile ToolResult lastResult;
        PermissionProbeRuntime(String tool, String args) { this.tool = tool; this.args = args; }
        @Override public void bindToolExecutor(ToolExecutor value) { this.executor = value; }
        @Override public void start(AgentRequest request, java.util.function.Consumer<AgentEvent> sink) {
            sink.accept(AgentEvent.of(request.sessionId(), AgentEvent.Type.START, "permission probe"));
            lastResult = executor == null ? null : executor.invoke(request.sessionId(), tool, args);
            sink.accept(AgentEvent.of(request.sessionId(), AgentEvent.Type.TOOL_CALL, "", tool, null));
            sink.accept(AgentEvent.of(request.sessionId(), AgentEvent.Type.TOOL_RESULT, "", tool,
                    lastResult == null ? null : lastResult.payloadJson()));
            sink.accept(AgentEvent.of(request.sessionId(), AgentEvent.Type.DONE, "done"));
        }
        @Override public void cancel(String sessionId) { }
        @Override public boolean available() { return true; }
    }

    private static AgentDataGrant benchmarkGrant() {
        return AgentDataGrant.explicit(Set.of(
                AgentPolicy.TOOL_TODAY_SUMMARY, AgentPolicy.TOOL_ANALYSIS_QUERY,
                AgentPolicy.TOOL_WEEKLY_REVIEW, AgentPolicy.TOOL_NUTRITION_TARGETS,
                AgentPolicy.TOOL_TRAINING_HISTORY, AgentPolicy.TOOL_MUSCLE_VOLUME,
                AgentPolicy.TOOL_DIET_SUMMARY, AgentPolicy.TOOL_BODY_METRICS,
                AgentPolicy.TOOL_SCHEDULE_QUERY, AgentPolicy.TOOL_MEMORY_SEARCH,
                AgentPolicy.TOOL_RUN_SKILL, AgentPolicy.TOOL_PROFILE_SUMMARY,
                AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT),
                LocalDate.now().minusDays(180), LocalDate.now().plusDays(30), 100, true, false);
    }

    private static AgentGateway buildGateway(String runtimeName, Path data) {
        ToolRegistry registry = new ToolRegistry();
        if ("offline".equals(runtimeName)) {
            boolean baseline = "baseline".equals(System.getProperty("benchmark.routing", "m6"));
            ToolRegistry offlineRegistry = new ToolRegistry();
            return new AgentGateway(new LegacyOfflineRuntime(offlineRegistry, !baseline), offlineRegistry);
        }
        if ("online".equals(runtimeName)) {
            return new AgentGateway(new OpenAiCompatibleRuntime(registry, new ContextBuilder(registry)), registry);
        }
        if ("pi".equals(runtimeName)) {
            String endpoint = util.AppPreferences.getString(AiAnalysisService.KEY_ENDPOINT, "").trim();
            String model = util.AppPreferences.getString(AiAnalysisService.KEY_MODEL, "").trim();
            String key = AiAnalysisService.loadApiKey();
            Path prod = Path.of("agent-sidecar", "production").toAbsolutePath();
            Map<String, String> env = new LinkedHashMap<>();
            env.put("PI_SIDECAR_MODEL_MODE", "real");
            String baseUrl = endpoint.endsWith("/chat/completions")
                    ? endpoint.substring(0, endpoint.length() - "/chat/completions".length()) : endpoint;
            env.put("PI_SIDECAR_OPENAI_BASE_URL", baseUrl);
            env.put("PI_SIDECAR_OPENAI_MODEL", model);
            env.put("PI_SIDECAR_OPENAI_API_KEY", key == null ? "" : key);
            env.put("PI_SIDECAR_TOOL_EXEC", "proxy");
            PiConfig config = new PiConfig(true,
                    List.of(prod.resolve("node.exe").toString(), prod.resolve("app/dist/main.js").toString()),
                    data.resolve("pi-work"), data.resolve("pi-agent"), 30000L, 180000L, env,
                    prod.resolve("fa-pi-supervisor.exe"));
            if (!config.isRunnable()) {
                throw new IllegalStateException("Pi 生产文件/闸门不可运行；未启动付费模型");
            }
            return new AgentGateway(new PiSidecarRuntime(config, registry, new ContextBuilder(registry)), registry);
        }
        return AgentGateway.offline();
    }

    private static Map<String, Object> seed() {
        LocalDate today = LocalDate.now();
        TrainingPlan plan = new TrainingPlan("M6 Benchmark Plan");
        Exercise bench = new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        Exercise squat = new Exercise("Back Squat", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        Exercise row = new Exercise("Barbell Row", MuscleGroup.BACK, ExerciseType.WEIGHTED);
        plan.addExercise(bench); plan.addExercise(squat); plan.addExercise(row);
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        TrainingSessionStorage sessions = new TrainingSessionStorage();
        int sessionCount = 0;
        int benchWindow30Sessions = 0;
        for (int i = 0; i < 12; i++) {
            // 从今天起每 7 天一次：保证任何星期几运行，自然周/滚动周都稳定有 1 次，
            // 避免“没有”类文案随星期几漂移（此前的 44/44 依赖 2026-12-01 恰好是周一）。
            LocalDate date = today.minusDays(i * 7L);
            TrainingSession session = new TrainingSession(date);
            session.setClientId("bench-session-" + i); session.setUuid("bench-session-" + i);
            session.setStatus(TrainingSession.STATUS_COMPLETED);
            session.setLocalStartedAt(date + "T08:00:00Z"); session.setEndedAt(date + "T09:00:00Z");
            addSets(session, bench, 60 + (11 - i) * 2.5, 3, 8);
            addSets(session, squat, 80 + (11 - i) * 2.5, 3, 5);
            addSets(session, row, 45 + (11 - i) * 1.5, 3, 10);
            sessions.saveSessionStrict(plan, session, null, null);
            sessionCount++;
            if (!date.isBefore(today.minusDays(29))) {
                benchWindow30Sessions++;
            }
        }
        DietStorage diet = new DietStorage();
        int lastMonthRecordedDays = 0;
        for (int i = 0; i < 14; i++) {
            LocalDate date = today.minusDays(i);
            diet.addEntry(DietEntry.newEntry(date, "Breakfast", "Oats", 350, 18, 55, 6,
                    DietEntry.BASIS_TOTAL, null, i < 10 ? DietEntry.COMPLETE : DietEntry.PARTIAL,
                    DietEntry.PROVENANCE_MANUAL));
            diet.addEntry(DietEntry.newEntry(date, "Lunch", "Rice bowl", 600, 30, 80, 15,
                    DietEntry.BASIS_TOTAL, null, i < 10 ? DietEntry.COMPLETE : DietEntry.PARTIAL,
                    DietEntry.PROVENANCE_MANUAL));
            if (date.getYear() != today.getYear() || date.getMonth() != today.getMonth()) {
                lastMonthRecordedDays++;
            }
        }
        BodyDataStorage body = new BodyDataStorage();
        for (int i = 0; i < 10; i++) {
            BodyMeasurement measurement = new BodyMeasurement(today.minusDays(i * 7L));
            measurement.setWeight(80.0 - i * 0.25); body.saveBodyData(measurement);
        }
        FitnessProfileStore.save(FitnessProfile.of(32, Sex.MALE, 178.0, NutritionGoal.MUSCLE_GAIN,
                ActivityLevel.MODERATE, MacroPreference.HIGH_PROTEIN, "intermediate", 4, false, false, false));
        MemoryService memory = new MemoryService();
        memory.remember(null, MemoryService.Category.PREFERENCE, "training_time", "早上训练",
                "benchmark", MemoryService.Confidence.USER_CONFIRMED);
        memory.remember(null, MemoryService.Category.PROFILE, "training_time", "晚上训练",
                "benchmark", MemoryService.Confidence.USER_CONFIRMED);
        memory.remember(null, MemoryService.Category.GOAL, "target_weight", "目标 78kg",
                "benchmark", MemoryService.Confidence.USER_CONFIRMED);
        for (int i = 1; i <= 6; i++) {
            PlannedWorkoutStore.NewScheduledWorkout workout = new PlannedWorkoutStore.NewScheduledWorkout(
                    plan.getName(), today.plusDays(i), "Bench Day", "chest", "bench-v1", "",
                    List.of(new PlannedWorkoutStore.PlannedExercise("Bench Press", 3, 8, 9, 70)),
                    "PLANNED");
            Database.inTransaction(connection -> PlannedWorkoutStore.insertScheduled(connection, workout),
                    "seed benchmark schedule");
        }
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("today", today.toString());
        facts.put("window28Sessions", 4);
        facts.put("window7Sessions", 1);
        facts.put("benchWindowSessions", 4);
        facts.put("benchWindowSets", 12);
        // "这一个月" 按应用内 30 天约定解析：最近 30 天内的卧推次数/组数。
        facts.put("benchWindowSessions30", benchWindow30Sessions);
        facts.put("benchWindowSets30", benchWindow30Sessions * 3);
        facts.put("benchTopWeight", 87.5);
        facts.put("muscleSessionCount", 4);
        facts.put("dietRecordedDays", 14);
        facts.put("dietCompleteDays", 10);
        facts.put("dietPartialDays", 4);
        facts.put("dietWeekRecordedDays", 7);
        facts.put("dietLastMonthRecordedDays", lastMonthRecordedDays);
        facts.put("bodyCount", 10);
        facts.put("scheduleCount", 6);
        facts.put("memoryConflictKey", "training_time");
        facts.put("memoryCount", 3);
        facts.put("profileGoal", "MUSCLE_GAIN");
        facts.put("trainingCount", sessionCount);
        return facts;
    }

    private static void addSets(TrainingSession session, Exercise exercise, double weight, int sets, int reps) {
        List<TrainingSet> list = new ArrayList<>();
        for (int i = 0; i < sets; i++) {
            TrainingSet set = new TrainingSet(weight, reps);
            set.setClientId("set-" + UUID.randomUUID()); set.setUuid(set.getClientId());
            set.setState(TrainingSet.STATE_COMPLETED); set.setCompletedAt(session.getDate() + "T08:30:00Z");
            set.setRir(2.0); set.setRpe(8.0);
            list.add(set);
        }
        session.addRecord(new TrainingRecord(exercise, list, 8, 0));
    }

    private static Object path(Object root, String path) {
        if (root == null || path == null || path.isBlank()) return null;
        Object current = root;
        for (String part : path.split("\\.")) {
            if (current instanceof Map<?, ?> map) current = map.get(part);
            else if (current instanceof List<?> list && "length".equals(part)) return list.size();
            else return null;
        }
        return current;
    }

    private static boolean validEvidenceRef(String ref, Map<String, Object> facts) {
        if (ref == null || !ref.matches("[a-z][a-z0-9_-]*:\\S+")) return false;
        String prefix = ref.substring(0, ref.indexOf(':'));
        return Set.of("session", "diet", "body", "planned", "memory", "analysis", "metric", "weekly", "skill", "weight", "tdee-window")
                .contains(prefix);
    }

    private static long usageTokens(String payloadJson) {
        try {
            Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(payloadJson));
            Object usage = payload.get("usage");
            if (usage instanceof Map<?, ?> map) return (long) SimpleJson.number(SimpleJson.asObject(map), "totalTokens", 0);
        } catch (RuntimeException ignored) { }
        return 0;
    }

    private static Map<String, Object> reportSkeleton(String runtime, int tasks, Map<String, Object> facts,
                                                       String status, String note) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schemaVersion", 2); report.put("taskSet", "agent-eval/tasks-v2.json");
        report.put("runtime", runtime); report.put("status", status); report.put("tasks", tasks);
        report.put("asOf", AS_OF); report.put("facts", facts);
        if (note != null) report.put("note", note);
        return report;
    }

    private static double ratio(int numerator, int denominator) {
        return denominator == 0 ? 0 : Math.round(10000.0 * numerator / denominator) / 10000.0;
    }

    private static List<Map<String, Object>> loadTasks(Path file) throws Exception {
        Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(Files.readString(file)));
        List<Map<String, Object>> tasks = new ArrayList<>();
        for (Object item : SimpleJson.asArray(root.get("tasks"))) tasks.add(SimpleJson.asObject(item));
        return tasks;
    }

    private static List<String> strings(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) for (Object item : list) if (item instanceof String text) result.add(text);
        return result;
    }

    private static String arg(String[] args, String key, String fallback) {
        for (int i = 0; i + 1 < args.length; i++) if (key.equals(args[i])) return args[i + 1];
        return fallback;
    }

    private static void write(Path out, Map<String, Object> report) throws Exception {
        Files.createDirectories(out.getParent());
        Files.writeString(out, JsonWrite.write(report));
    }

    private static final class JsonWrite {
        static String write(Object value) {
            StringBuilder sb = new StringBuilder(); write(sb, value); return sb.toString();
        }
        private static void write(StringBuilder sb, Object value) {
            if (value == null) { sb.append("null"); return; }
            if (value instanceof String text) { sb.append(quote(text)); return; }
            if (value instanceof Number || value instanceof Boolean) { sb.append(value); return; }
            if (value instanceof Map<?, ?> map) {
                sb.append('{'); boolean first = true;
                for (Map.Entry<?, ?> e : map.entrySet()) { if (!first) sb.append(','); first = false;
                    sb.append(quote(String.valueOf(e.getKey()))).append(':'); write(sb, e.getValue()); }
                sb.append('}'); return;
            }
            if (value instanceof List<?> list) {
                sb.append('['); boolean first = true;
                for (Object item : list) { if (!first) sb.append(','); first = false; write(sb, item); }
                sb.append(']'); return;
            }
            sb.append(quote(String.valueOf(value)));
        }
        private static String quote(String text) {
            StringBuilder sb = new StringBuilder("\"");
            for (char c : text.toCharArray()) {
                switch (c) { case '"': sb.append("\\\""); break; case '\\': sb.append("\\\\"); break;
                    case '\n': sb.append("\\n"); break; case '\r': sb.append("\\r"); break;
                    default: if (c < 32) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c); }
            }
            return sb.append('"').toString();
        }
    }
}
