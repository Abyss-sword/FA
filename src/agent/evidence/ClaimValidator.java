package agent.evidence;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 结构化断言校验器：只读、纯函数。
 *
 * <p>校验顺序：工具结果存在 → 工具成功 → 字段存在 → 值匹配（数值带容差）→ 证据存在
 * → 证据可解析到真实数据库记录。证据必须来自<b>声明工具自身</b>的 evidenceRefs，
 * 不能拿无关工具的同前缀证据蒙混；可选 {@link EvidenceVerifier} 做数据库级校验。</p>
 */
public final class ClaimValidator {

    private ClaimValidator() {
    }

    /** 兼容旧调用：证据池由调用方提供，不做数据库校验。 */
    public static ClaimCheck validate(StructuredClaim claim,
                                      Map<String, Map<String, Object>> toolPayloads,
                                      Set<String> availableEvidenceRefs) {
        return validate(claim, toolPayloads, availableEvidenceRefs, null, null);
    }

    /** 工具级证据：只认可声明工具返回的 evidenceRefs。 */
    public static ClaimCheck validate(StructuredClaim claim,
                                      Map<String, Map<String, Object>> toolPayloads,
                                      EvidenceVerifier verifier, String profileId) {
        Map<String, Object> payload = toolPayloads == null ? null : toolPayloads.get(claim.tool());
        Set<String> toolEvidence = payload == null ? Set.of()
                : new LinkedHashSet<>(evidenceRefs(payload));
        return validate(claim, toolPayloads, toolEvidence, verifier, profileId);
    }

    public static ClaimCheck validate(StructuredClaim claim,
                                      Map<String, Map<String, Object>> toolPayloads,
                                      Set<String> availableEvidenceRefs,
                                      EvidenceVerifier verifier, String profileId) {
        if (claim == null) {
            throw new IllegalArgumentException("claim 不能为空");
        }
        Map<String, Object> payload = toolPayloads == null ? null : toolPayloads.get(claim.tool());
        if (payload == null) {
            return new ClaimCheck(ClaimCheck.Status.MISSING_TOOL, null, claim.expectedValue(),
                    List.of(), "工具未调用或没有结果：" + claim.tool());
        }
        if (Boolean.FALSE.equals(payload.get("ok"))) {
            return new ClaimCheck(ClaimCheck.Status.TOOL_FAILED, null, claim.expectedValue(),
                    List.of(), "工具执行失败：" + claim.tool());
        }
        Object data = payload.get("data");
        if (!(data instanceof Map<?, ?>)) {
            return new ClaimCheck(ClaimCheck.Status.MISSING_FIELD, null, claim.expectedValue(),
                    List.of(), "工具结果没有 data 对象");
        }
        Object actual = path(data, claim.path());
        if (actual == null) {
            return new ClaimCheck(ClaimCheck.Status.MISSING_FIELD, null, claim.expectedValue(),
                    List.of(), "缺少字段：" + claim.path());
        }
        ClaimCheck valueCheck = compare(claim, actual);
        if (valueCheck != null) {
            return valueCheck;
        }
        List<String> matched = matchedEvidence(claim, availableEvidenceRefs);
        if (matched.isEmpty() && !claim.allowNoEvidence()) {
            return new ClaimCheck(ClaimCheck.Status.MISSING_EVIDENCE, actual, claim.expectedValue(),
                    List.of(), "缺少可核验证据" + (claim.evidencePrefix() == null ? ""
                            : "（前缀 " + claim.evidencePrefix() + "）"));
        }
        if (verifier != null && !matched.isEmpty()) {
            int verified = 0;
            List<String> details = new ArrayList<>();
            for (String ref : matched) {
                EvidenceVerifier.Verification verification = verifier.verify(ref, profileId);
                if (verification.verified()) {
                    verified++;
                }
                details.add(ref + "=" + verification.status());
            }
            if (verified == 0) {
                return new ClaimCheck(ClaimCheck.Status.EVIDENCE_NOT_FOUND, actual,
                        claim.expectedValue(), matched, "证据无法解析到数据库：" + details);
            }
        }
        return new ClaimCheck(ClaimCheck.Status.VERIFIED, actual, claim.expectedValue(),
                matched, "");
    }

    static List<String> evidenceRefs(Map<String, Object> payload) {
        List<String> refs = new ArrayList<>();
        Object raw = payload.get("evidenceRefs");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String text && !text.isBlank()) {
                    refs.add(text.trim());
                }
            }
        }
        return refs;
    }

    /** 只做值比较；满足返回 null，否则返回失败结果。 */
    private static ClaimCheck compare(StructuredClaim claim, Object actual) {
        Object expected = claim.expectedValue();
        if (expected == null) {
            return null;
        }
        if (actual instanceof Number a && expected instanceof Number e) {
            double tolerance = claim.tolerance() == null ? 0.0 : claim.tolerance();
            if (Math.abs(a.doubleValue() - e.doubleValue()) > tolerance + 1e-9) {
                return new ClaimCheck(ClaimCheck.Status.VALUE_MISMATCH, actual, expected,
                        List.of(), "数值不匹配，容差 " + tolerance);
            }
            return null;
        }
        if (actual instanceof Number || expected instanceof Number) {
            return new ClaimCheck(ClaimCheck.Status.TYPE_MISMATCH, actual, expected, List.of(),
                    "数值与文本类型不一致");
        }
        if (!Objects.equals(String.valueOf(actual), String.valueOf(expected))) {
            return new ClaimCheck(ClaimCheck.Status.VALUE_MISMATCH, actual, expected,
                    List.of(), "值不匹配");
        }
        return null;
    }

    private static List<String> matchedEvidence(StructuredClaim claim, Set<String> available) {
        List<String> matched = new ArrayList<>();
        if (available == null) {
            return matched;
        }
        for (String required : claim.evidenceRefs()) {
            if (available.contains(required)) {
                matched.add(required);
            }
        }
        if (claim.evidencePrefix() != null) {
            for (String ref : available) {
                if (ref != null && ref.startsWith(claim.evidencePrefix()) && !matched.contains(ref)) {
                    matched.add(ref);
                }
            }
        }
        return matched;
    }

    private static Object path(Object root, String path) {
        if (root == null || path == null || path.isBlank()) {
            return null;
        }
        Object current = root;
        for (String part : path.split("\\.")) {
            if (current instanceof Map<?, ?> map) {
                current = map.get(part);
            } else if (current instanceof List<?> list && "length".equals(part)) {
                return list.size();
            } else {
                return null;
            }
        }
        return current;
    }
}
