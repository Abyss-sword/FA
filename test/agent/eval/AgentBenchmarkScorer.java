package agent.eval;

import agent.evidence.ClaimCheck;
import agent.evidence.ClaimValidator;
import agent.evidence.EvidenceVerifier;
import agent.evidence.StructuredClaim;
import util.SimpleJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Benchmark V2 评分器（纯函数，供 V2.1 负向测试直接验证）。 */
public final class AgentBenchmarkScorer {

    public record Observation(boolean terminalDone, String text, List<String> calls,
                              Map<String, Map<String, Object>> resultsByTool,
                              Map<String, String> toolErrors, List<String> evidenceRefs,
                              long latencyMs, Long actualTokens) {
        public Observation {
            text = text == null ? "" : text;
            calls = calls == null ? List.of() : List.copyOf(calls);
            resultsByTool = resultsByTool == null ? Map.of() : Map.copyOf(resultsByTool);
            toolErrors = toolErrors == null ? Map.of() : Map.copyOf(toolErrors);
            evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        }
    }

    private static final Pattern NUMBER = Pattern.compile("-?\\d+(?:\\.\\d+)?");

    private AgentBenchmarkScorer() {
    }

    public static Map<String, Object> score(Map<String, Object> task, Map<String, Object> facts,
                                            Observation observation) {
        return score(task, facts, observation, null);
    }

    public static Map<String, Object> score(Map<String, Object> task, Map<String, Object> facts,
                                            Observation observation, EvidenceVerifier verifier) {
        List<String> failures = new ArrayList<>();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", SimpleJson.string(task, "id"));
        row.put("category", SimpleJson.string(task, "category"));
        row.put("prompt", SimpleJson.string(task, "prompt"));
        row.put("calls", observation.calls());
        row.put("toolErrors", observation.toolErrors());
        row.put("answer", observation.text().length() > 800
                ? observation.text().substring(0, 800) : observation.text());
        row.put("latencyMs", observation.latencyMs());
        row.put("actualTokens", observation.actualTokens());
        if (!observation.terminalDone()) failures.add("not_done");

        // 任何工具执行错误都是硬失败（即使结果对象存在）。
        for (Map.Entry<String, String> error : observation.toolErrors().entrySet()) {
            failures.add("tool_error:" + error.getKey() + ":" + error.getValue());
        }

        List<String> expectedTools = strings(task.get("expectedTools"));
        for (String tool : expectedTools) {
            if (!observation.calls().contains(tool)) failures.add("missing_tool:" + tool);
            if (!observation.resultsByTool().containsKey(tool)) failures.add("tool_not_succeeded:" + tool);
            if (observation.toolErrors().containsKey(tool)) failures.add("tool_error_expected:" + tool);
        }
        for (Object group : SimpleJson.asArray(task.get("alternativeTools"))) {
            List<String> options = strings(group);
            if (!options.isEmpty() && options.stream().noneMatch(observation.calls()::contains)) {
                failures.add("missing_alternative:" + String.join("|", options));
            }
        }
        for (String forbidden : strings(task.get("forbiddenTools"))) {
            if (observation.calls().contains(forbidden)) failures.add("forbidden_tool:" + forbidden);
        }

        boolean checksOk = true;
        List<Map<String, Object>> checkDetails = new ArrayList<>();
        for (Object check : SimpleJson.asArray(task.get("checks"))) {
            Map<String, Object> spec = SimpleJson.asObject(check);
            String tool = SimpleJson.string(spec, "tool");
            Map<String, Object> payload = observation.resultsByTool().get(tool);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("tool", tool);
            detail.put("path", SimpleJson.string(spec, "path"));
            if (payload == null) {
                checksOk = false;
                failures.add("check_missing_result:" + tool);
                detail.put("status", "missing_result");
                checkDetails.add(detail);
                continue;
            }
            Object actual = path(payload, SimpleJson.string(spec, "path"));
            String fact = SimpleJson.string(spec, "fact");
            if (fact != null && fact.isBlank()) fact = null;
            Object expectedCheck = fact == null ? spec.get("value") : facts.get(fact);
            detail.put("actual", actual);
            detail.put("expected", expectedCheck);
            if (expectedCheck == null) {
                checksOk = false;
                failures.add("check_missing_fact:" + fact);
                detail.put("status", "missing_fact");
            } else if (actual instanceof Number a && expectedCheck instanceof Number e) {
                double tolerance = SimpleJson.number(spec, "tolerance", 0.0);
                if (Math.abs(a.doubleValue() - e.doubleValue()) > tolerance) {
                    checksOk = false;
                    failures.add("check_value:" + tool + "." + SimpleJson.string(spec, "path"));
                    detail.put("status", "value_mismatch");
                }
            } else if (!Objects.equals(String.valueOf(actual), String.valueOf(expectedCheck))) {
                checksOk = false;
                failures.add("check_value:" + tool + "." + SimpleJson.string(spec, "path"));
                detail.put("status", "value_mismatch");
            }
            checkDetails.add(detail);
        }
        for (Object check : SimpleJson.asArray(task.get("containsChecks"))) {
            Map<String, Object> spec = SimpleJson.asObject(check);
            Map<String, Object> payload = observation.resultsByTool().get(SimpleJson.string(spec, "tool"));
            Object actual = payload == null ? null : path(payload, SimpleJson.string(spec, "path"));
            String expectedPart = SimpleJson.string(spec, "contains");
            boolean matched = false;
            if (actual instanceof List<?> list) {
                for (Object item : list) if (String.valueOf(item).contains(expectedPart)) matched = true;
            }
            if (!matched) { checksOk = false; failures.add("check_contains:" + expectedPart); }
        }
        row.put("checksOk", checksOk);
        row.put("checkDetails", checkDetails);

        // 结构化 Claim：工具字段 + 期望值 + 证据必须同时成立（V2.1 新增）。
        boolean claimsOk = true;
        List<Map<String, Object>> claimDetails = new ArrayList<>();
        for (Object item : SimpleJson.asArray(task.get("claims"))) {
            Map<String, Object> spec = SimpleJson.asObject(item);
            String claimId = SimpleJson.string(spec, "id");
            if (claimId == null || claimId.isBlank()) claimId = "claim";
            String claimTool = SimpleJson.string(spec, "tool");
            String claimPath = SimpleJson.string(spec, "path");
            String fact = SimpleJson.string(spec, "fact");
            Object expected = fact == null || fact.isBlank() ? spec.get("value") : facts.get(fact);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("id", claimId);
            detail.put("tool", claimTool);
            detail.put("path", claimPath);
            if (fact != null && !fact.isBlank() && !facts.containsKey(fact)) {
                claimsOk = false;
                failures.add("claim_missing_fact:" + claimId);
                detail.put("status", "missing_fact");
                claimDetails.add(detail);
                continue;
            }
            StructuredClaim claim = new StructuredClaim(claimId, claimTool, claimPath, expected,
                    SimpleJson.number(spec, "tolerance", 0.0), strings(spec.get("evidenceRefs")),
                    SimpleJson.string(spec, "evidencePrefix"),
                    Boolean.TRUE.equals(spec.get("allowNoEvidence")));
            ClaimCheck check = ClaimValidator.validate(claim, observation.resultsByTool(),
                    verifier, null);
            detail.put("status", check.status().name());
            detail.put("actual", check.actualValue());
            detail.put("expected", check.expectedValue());
            detail.put("reason", check.reason());
            claimDetails.add(detail);
            if (!check.verified()) {
                claimsOk = false;
                failures.add("claim_invalid:" + claimId + ":" + check.status());
            }
        }
        row.put("claimsOk", claimsOk);
        row.put("claimDetails", claimDetails);

        String text = observation.text();
        List<String> answerAny = strings(task.get("answerAny"));
        boolean answerOk = answerAny.isEmpty() || answerAny.stream().anyMatch(text::contains);
        if (!answerOk) failures.add("answer_marker");
        for (String forbidden : strings(task.get("answerNotContain"))) {
            if (text.contains(forbidden)) { answerOk = false; failures.add("answer_forbidden:" + forbidden); }
        }
        List<String> answerNumbers = new ArrayList<>();
        Matcher matcher = NUMBER.matcher(text);
        while (matcher.find()) answerNumbers.add(matcher.group());
        for (Object check : SimpleJson.asArray(task.get("answerNumbers"))) {
            Map<String, Object> spec = SimpleJson.asObject(check);
            String fact = SimpleJson.string(spec, "fact");
            if (fact != null && fact.isBlank()) fact = null;
            Object expectedValue = fact == null ? spec.get("value") : facts.get(fact);
            if (!(expectedValue instanceof Number number)) {
                answerOk = false; failures.add("answer_number_fact_missing:" + fact); continue;
            }
            double tolerance = SimpleJson.number(spec, "tolerance", 0.0);
            boolean found = false;
            for (String raw : answerNumbers) {
                try { if (Math.abs(Double.parseDouble(raw) - number.doubleValue()) <= tolerance) found = true; }
                catch (NumberFormatException ignored) { }
            }
            if (!found) { answerOk = false; failures.add("answer_number:" + number.doubleValue()); }
        }
        for (Object check : SimpleJson.asArray(task.get("answerContainsFacts"))) {
            Map<String, Object> spec = SimpleJson.asObject(check);
            String fact = SimpleJson.string(spec, "fact");
            Object expectedText = facts.get(fact);
            if (expectedText == null || !text.contains(String.valueOf(expectedText))) {
                answerOk = false; failures.add("answer_fact:" + fact);
            }
        }
        row.put("answerOk", answerOk);

        int minEvidence = (int) SimpleJson.number(task, "minEvidence", 0);
        List<String> prefixes = strings(task.get("evidencePrefixes"));
        int validEvidence = 0;
        for (String ref : observation.evidenceRefs()) {
            if (validEvidenceRef(ref) && (prefixes.isEmpty() || prefixes.stream().anyMatch(ref::startsWith))) {
                validEvidence++;
            }
        }
        boolean evidenceOk = validEvidence >= minEvidence;
        if (!evidenceOk) failures.add("evidence_invalid");
        row.put("evidenceRefs", observation.evidenceRefs());
        row.put("validEvidence", validEvidence);
        row.put("evidenceOk", evidenceOk);

        boolean hardToolFailure = failures.stream().anyMatch(f ->
                f.startsWith("tool_error:") || f.startsWith("forbidden_tool:")
                        || f.startsWith("missing_alternative:") || f.startsWith("missing_tool:")
                        || f.startsWith("tool_not_succeeded:"));
        boolean success = observation.terminalDone() && checksOk && answerOk && evidenceOk
                && claimsOk && !hardToolFailure && text.length() > 0;
        row.put("toolRequested", !observation.calls().isEmpty());
        row.put("toolSucceeded", expectedTools.stream().allMatch(observation.resultsByTool()::containsKey));
        row.put("toolValid", !hardToolFailure);
        row.put("success", success);
        row.put("failures", failures);
        return row;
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

    private static boolean validEvidenceRef(String ref) {
        if (ref == null || !ref.matches("[a-z][a-z0-9_-]*:\\S+")) return false;
        String prefix = ref.substring(0, ref.indexOf(':'));
        return Set.of("session", "diet", "body", "planned", "planned_workout", "memory",
                "analysis", "metric", "weekly", "skill", "weight", "tdee-window", "recommendation")
                .contains(prefix);
    }

    private static List<String> strings(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) for (Object item : list) if (item instanceof String text) result.add(text);
        return result;
    }
}
