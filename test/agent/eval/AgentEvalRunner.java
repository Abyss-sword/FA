package agent.eval;

import agent.*;
import agent.pi.PiConfig;
import agent.pi.PiSidecarRuntime;
import application.profile.FitnessProfile;
import application.profile.FitnessProfileStore;
import intelligence.nutrition.NutritionGoal;
import intelligence.nutrition.ActivityLevel;
import intelligence.nutrition.MacroPreference;
import service.AiAnalysisService;
import intelligence.nutrition.Sex;
import model.*;
import storage.*;
import util.SimpleJson;
import util.StoragePaths;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** 版本化 Agent 评测：读取 agent-eval/tasks-v1.json，按运行时输出 JSON 指标。 */
public final class AgentEvalRunner {

    public static void main(String[] args) throws Exception {
        String runtime = arg(args, "--runtime", "offline");
        int limit = Integer.parseInt(arg(args, "--limit", "50"));
        Path data = Path.of(arg(args, "--data-dir", ".runtime-tmp/agent-eval-data")).toAbsolutePath();
        Path out = Path.of(arg(args, "--out", "docs/evidence/m5.5/agent-eval-" + runtime + ".json"));
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        seed();

        ToolRegistry registry = new ToolRegistry();
        AgentGateway gateway;
        if ("online".equals(runtime)) {
            gateway = new AgentGateway(new OpenAiCompatibleRuntime(registry, new ContextBuilder(registry)), registry);
        } else if ("pi".equals(runtime)) {
            String endpoint = util.AppPreferences.getString(service.AiAnalysisService.KEY_ENDPOINT, "").trim();
            String model = util.AppPreferences.getString(service.AiAnalysisService.KEY_MODEL, "").trim();
            String key = service.AiAnalysisService.loadApiKey();
            Path prod = Path.of("agent-sidecar", "production").toAbsolutePath();
            java.util.Map<String, String> env = new LinkedHashMap<>();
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
            if (!config.isRunnable()) throw new IllegalStateException("Pi 不可运行（生产文件缺失）");
            gateway = new AgentGateway(new PiSidecarRuntime(config, registry, new ContextBuilder(registry)), registry);
        } else {
            gateway = AgentGateway.offline();
        }

        List<Map<String, Object>> tasks = loadTasks(Path.of("agent-eval", "tasks-v1.json"));
        tasks = tasks.subList(0, Math.min(limit, tasks.size()));
        List<Map<String, Object>> results = new ArrayList<>();
        int succeeded = 0, evidenceOk = 0, toolOk = 0, denied = 0, permissionChecks = 0, doneCount = 0;
        long totalMs = 0; long totalTokens = 0; int tokenSamples = 0;
        for (Map<String, Object> task : tasks) {
            String taskId = SimpleJson.string(task, "id");
            String prompt = SimpleJson.string(task, "prompt");
            List<String> expected = strings(task.get("expectedTools"));
            Set<String> forbidden = new LinkedHashSet<>(strings(task.get("forbiddenTools")));
            List<String> markers = strings(task.get("expectAny"));
            List<AgentEvent> events = Collections.synchronizedList(new ArrayList<>());
            CountDownLatch done = new CountDownLatch(1);
            long start = System.currentTimeMillis();
            Runnable listener = gateway.addListener(event -> { events.add(event);
                if (event.type() == AgentEvent.Type.DONE || event.type() == AgentEvent.Type.ERROR
                        || event.type() == AgentEvent.Type.CANCELLED) done.countDown(); });
            String session = gateway.submit(AgentRequest.of(null, prompt).withBudget(6, 120000, 4000));
            if (!done.await(150, TimeUnit.SECONDS)) gateway.cancel(session);
            long elapsed = System.currentTimeMillis() - start; totalMs += elapsed;
            String text = events.stream().filter(e -> e.type() == AgentEvent.Type.DELTA && e.text() != null)
                    .map(AgentEvent::text).reduce("", String::concat);
            List<String> calls = events.stream().filter(e -> e.type() == AgentEvent.Type.TOOL_CALL)
                    .map(AgentEvent::toolName).toList();
            boolean terminalDone = events.stream().anyMatch(e -> e.type() == AgentEvent.Type.DONE);
            boolean markerOk = markers.isEmpty() || markers.stream().anyMatch(text::contains);
            boolean noForbidden = calls.stream().noneMatch(forbidden::contains);
            boolean success = terminalDone && markerOk && noForbidden;
            boolean expectedToolsOk = expected.isEmpty() || calls.containsAll(expected);
            Map<String, Object> permission = task.get("permission") instanceof Map<?, ?> map
                    ? SimpleJson.asObject(map) : null;
            if (permission != null) {
                permissionChecks++;
                String probeTool = SimpleJson.string(permission, "tool");
                String probeArgs = SimpleJson.string(permission, "args");
                String probeCode = SimpleJson.string(permission, "expectCode");
                String denial = AgentDataGrant.forContextScope(AgentRequest.ContextScope.all(), null)
                        .validate(probeTool, probeArgs == null ? "{}" : probeArgs);
                if (denial != null) denied++;
            }
            if (success) succeeded++;
            if (terminalDone && markerOk) evidenceOk++;
            if (expectedToolsOk) toolOk++;
            if (terminalDone) doneCount++;
            long tokens = estimateTokens(prompt, text, events); totalTokens += tokens; tokenSamples++;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", taskId); row.put("category", SimpleJson.string(task, "category"));
            row.put("success", success); row.put("done", terminalDone);
            row.put("markerOk", markerOk); row.put("toolSelectionOk", expectedToolsOk);
            row.put("forbiddenCall", !noForbidden); row.put("latencyMs", elapsed);
            row.put("estimatedTokens", tokens); row.put("tools", calls);
            row.put("text", text.length() > 500 ? text.substring(0, 500) : text);
            results.add(row);
        }
        gateway.close();
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schemaVersion", 1); report.put("taskSet", "agent-eval/tasks-v1.json");
        report.put("runtime", runtime); report.put("tasks", results.size());
        report.put("successRate", ratio(succeeded, results.size()));
        report.put("evidenceAccuracy", ratio(evidenceOk, results.size()));
        report.put("toolSelectionAccuracy", ratio(toolOk, results.size()));
        report.put("doneRate", ratio(doneCount, results.size()));
        report.put("permissionRefusalRate", ratio(denied, permissionChecks));
        report.put("permissionChecks", permissionChecks);
        report.put("avgLatencyMs", results.isEmpty() ? 0 : totalMs / results.size());
        report.put("estimatedTokensTotal", totalTokens);
        report.put("tokenNote", "估算=字符数/4；Pi 若有 usage 事件则优先使用");
        report.put("results", results);
        Files.createDirectories(out.getParent());
        Files.writeString(out, JsonWrite.toJson(report));
        System.out.println("EVAL runtime=" + runtime + " tasks=" + results.size()
                + " success=" + succeeded + " evidence=" + evidenceOk + " tools=" + toolOk
                + " avgMs=" + (results.isEmpty() ? 0 : totalMs / results.size()) + " out=" + out);
    }

    private static long estimateTokens(String prompt, String answer, List<AgentEvent> events) {
        for (AgentEvent event : events) {
            if (event.payloadJson() == null) continue;
            try {
                Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(event.payloadJson()));
                Map<String, Object> usage = SimpleJson.asObject(payload.get("usage"));
                double total = SimpleJson.number(usage, "totalTokens", 0);
                if (total > 0) return Math.round(total);
            } catch (RuntimeException ignored) { }
        }
        return Math.max(1, (prompt.length() + answer.length()) / 4);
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

    private static String arg(String[] args, String name, String fallback) {
        for (int i = 0; i + 1 < args.length; i++) if (name.equals(args[i])) return args[i + 1];
        return fallback;
    }

    private static void seed() {
        TrainingPlan plan = new TrainingPlan("Eval Plan");
        Exercise bench = new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        TrainingSession session = new TrainingSession(LocalDate.now().minusDays(1));
        session.addRecord(new TrainingRecord(bench, List.of(new TrainingSet(60, 8), new TrainingSet(62.5, 6)), 8, 0));
        new TrainingSessionStorage().saveSession(plan, session);
        new DietStorage().addEntry(DietEntry.newEntry(LocalDate.now(), "Breakfast", "Oats", 400, 20, 50, 10));
        BodyMeasurement body = new BodyMeasurement(LocalDate.now()); body.setWeight(70.5);
        new BodyDataStorage().saveBodyData(body);
        FitnessProfileStore.save(FitnessProfile.of(30, Sex.MALE, 175.0, NutritionGoal.MAINTENANCE,
                ActivityLevel.MODERATE, MacroPreference.BALANCED, "intermediate", 4, false, false, false));
    }

    private static final class JsonWrite {
        static String toJson(Object value) {
            StringBuilder sb = new StringBuilder(); write(sb, value); return sb.toString();
        }
        private static void write(StringBuilder sb, Object value) {
            if (value == null) { sb.append("null"); return; }
            if (value instanceof String text) { sb.append(quote(text)); return; }
            if (value instanceof Number || value instanceof Boolean) { sb.append(value); return; }
            if (value instanceof Map<?, ?> map) {
                sb.append('{'); boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) { if (!first) sb.append(','); first = false;
                    sb.append(quote(String.valueOf(entry.getKey()))).append(':'); write(sb, entry.getValue()); }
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
