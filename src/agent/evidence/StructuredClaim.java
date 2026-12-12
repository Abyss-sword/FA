package agent.evidence;

import java.util.List;

/**
 * 一条可验证的结构化断言：某个工具输出中的某个字段应当等于什么，并绑定证据。
 *
 * <p>用途：把"回答里说 4 次训练"从文字承诺变成可机检的 Claim——
 * 工具、字段路径、期望值、容差、证据前缀都必须能被真实工具结果满足。</p>
 *
 * @param id             断言 id（报告/失败定位）
 * @param tool           工具名
 * @param path           字段路径（相对工具 payload 的 data，支持 a.b 与 list.length）
 * @param expectedValue  期望值（Number/String/Boolean；null 表示只检查字段存在）
 * @param tolerance      数值容差（null/0 = 精确比较）
 * @param evidenceRefs   必须存在的证据引用（可空，配合 allowNoEvidence）
 * @param evidencePrefix 证据前缀要求（如 session:；可空）
 * @param allowNoEvidence 是否允许没有证据（纯存在性检查可置 true）
 */
public record StructuredClaim(String id, String tool, String path, Object expectedValue,
                              Double tolerance, List<String> evidenceRefs,
                              String evidencePrefix, boolean allowNoEvidence) {

    public StructuredClaim {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("claim id 不能为空");
        if (tool == null || tool.isBlank()) throw new IllegalArgumentException("claim tool 不能为空");
        if (path == null || path.isBlank()) throw new IllegalArgumentException("claim path 不能为空");
        if (tolerance != null && (!Double.isFinite(tolerance) || tolerance < 0)) {
            throw new IllegalArgumentException("tolerance 必须是非负有限数");
        }
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        evidencePrefix = evidencePrefix == null || evidencePrefix.isBlank() ? null : evidencePrefix.trim();
    }

    /** 只检查字段存在。 */
    public static StructuredClaim exists(String id, String tool, String path, String evidencePrefix) {
        return new StructuredClaim(id, tool, path, null, null, List.of(), evidencePrefix, false);
    }

    /** 数值断言 + 证据前缀。 */
    public static StructuredClaim number(String id, String tool, String path, double expected,
                                         double tolerance, String evidencePrefix) {
        return new StructuredClaim(id, tool, path, expected, tolerance, List.of(), evidencePrefix, false);
    }
}
