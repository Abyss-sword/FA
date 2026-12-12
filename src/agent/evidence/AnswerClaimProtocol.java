package agent.evidence;

import util.SimpleJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 生产回答协议：从最终回答中提取结构化 claims 块，剥离展示文本，并校验到工具结果/数据库。
 *
 * <p>协议块（回答末尾，最多一个）：</p>
 * <pre>
 * ```json
 * {"claims":[{"id":"c1","tool":"training_history","path":"returned","value":4,
 *             "tolerance":0,"evidence":["session:..."]}]}
 * ```
 * </pre>
 *
 * <p>只要回答声明了 claims 块，就强制校验：格式错误、缺证据、伪造证据、值与工具结果矛盾
 * 都使运行失败；没有 claims 块时不做无依据的数值审计。</p>
 */
public final class AnswerClaimProtocol {

    public record Parsed(String answerText, List<StructuredClaim> claims, boolean present,
                         boolean malformed) {
        public Parsed(String answerText, List<StructuredClaim> claims, boolean present) {
            this(answerText, claims, present, false);
        }
    }

    public record Report(boolean present, int total, int verified, boolean answerConsistent,
                         List<String> failures, List<ClaimCheck> checks) {
        public boolean ok() {
            return failures.isEmpty();
        }
    }

    private AnswerClaimProtocol() {
    }

    /** 提取回答末尾的 claims JSON 块并从展示文本中移除。 */
    public static Parsed parse(String answer) {
        String text = answer == null ? "" : answer;
        int marker = text.lastIndexOf("```json");
        if (marker < 0) {
            return new Parsed(text.trim(), List.of(), false);
        }
        int start = text.indexOf('{', marker);
        int fence = text.indexOf("```", marker + 3);
        String visibleWithoutBlock = text.substring(0, marker).trim();
        if (start < 0) {
            return new Parsed(visibleWithoutBlock, List.of(), true, true);
        }
        int limit = fence > 0 ? fence : text.length();
        int end = text.lastIndexOf('}', limit);
        if (end < start) {
            return new Parsed(visibleWithoutBlock, List.of(), true, true);
        }
        String json = text.substring(start, end + 1);
        List<StructuredClaim> claims = new ArrayList<>();
        try {
            Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(json));
            for (Object item : SimpleJson.asArray(root.get("claims"))) {
                Map<String, Object> claim = SimpleJson.asObject(item);
                String id = SimpleJson.string(claim, "id");
                String tool = SimpleJson.string(claim, "tool");
                String path = SimpleJson.string(claim, "path");
                if (tool == null || tool.isBlank() || path == null || path.isBlank()) {
                    continue;
                }
                List<String> refs = new ArrayList<>();
                for (Object ref : SimpleJson.asArray(claim.get("evidence"))) {
                    if (ref instanceof String value) refs.add(value);
                }
                claims.add(new StructuredClaim(id == null ? "c" + claims.size() : id, tool, path,
                        claim.get("value"), claim.get("tolerance") instanceof Number tolerance
                        ? tolerance.doubleValue() : null,
                        refs, SimpleJson.string(claim, "evidencePrefix"),
                        Boolean.TRUE.equals(claim.get("allowNoEvidence"))));
            }
        } catch (RuntimeException invalid) {
            return new Parsed(visibleWithoutBlock, List.of(), true, true);
        }
        if (claims.isEmpty()) {
            return new Parsed(visibleWithoutBlock, List.of(), true, true);
        }
        String visible = fence > 0 ? (text.substring(0, marker)
                + text.substring(fence + 3)).trim() : text.substring(0, marker).trim();
        return new Parsed(visible, List.copyOf(claims), true, false);
    }

    /** 校验 claims；answerConsistent 检查回答是否真的写出了已验证的数值/字符串。 */
    public static Report validate(Parsed parsed, Map<String, Map<String, Object>> toolPayloads,
                                  EvidenceVerifier verifier, String profileId) {
        if (parsed == null || !parsed.present()) {
            return new Report(false, 0, 0, true, List.of(), List.of());
        }
        if (parsed.malformed()) {
            return new Report(true, 0, 0, false, List.of("claims_malformed"), List.of());
        }
        if (parsed.claims().isEmpty()) {
            return new Report(true, 0, 0, false, List.of("claims_missing"), List.of());
        }
        List<ClaimCheck> checks = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        int verified = 0;
        boolean consistent = true;
        for (StructuredClaim claim : parsed.claims()) {
            ClaimCheck check = ClaimValidator.validate(claim, toolPayloads, verifier, profileId);
            checks.add(check);
            if (!check.verified()) {
                failures.add("claim_invalid:" + claim.id() + ":" + check.status());
                continue;
            }
            verified++;
            if (!appearsInAnswer(check.expectedValue(), parsed.answerText())) {
                consistent = false;
                failures.add("answer_missing_claim_value:" + claim.id());
            }
        }
        return new Report(true, parsed.claims().size(), verified, consistent,
                List.copyOf(failures), List.copyOf(checks));
    }

    private static boolean appearsInAnswer(Object expected, String answer) {
        if (expected == null || answer == null || answer.isBlank()) {
            return true;
        }
        if (expected instanceof Number number) {
            double value = number.doubleValue();
            String integer = String.valueOf((long) Math.rint(value));
            String decimal = String.format(java.util.Locale.ROOT, "%.1f", value);
            String decimalTrimmed = decimal.endsWith(".0")
                    ? decimal.substring(0, decimal.length() - 2) : decimal;
            return answer.contains(integer) || answer.contains(decimalTrimmed);
        }
        return answer.contains(String.valueOf(expected));
    }
}
