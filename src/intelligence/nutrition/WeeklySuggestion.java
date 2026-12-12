package intelligence.nutrition;

import intelligence.JsonText;

import java.util.List;

/**
 * 周报建议：稳定建议码 + 审计文本 + 证据来源，由 UI 本地化展示。
 *
 * @param code        建议码（见 {@link NutritionFlags}）
 * @param message     人类可读说明（审计用）
 * @param evidenceRefs 证据来源
 */
public record WeeklySuggestion(String code, String message, List<String> evidenceRefs) {

    public WeeklySuggestion {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("建议码不能为空");
        }
        code = code.trim();
        message = message == null ? "" : message.trim();
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
    }

    /** 序列化为 JSON。 */
    public String toJson() {
        return JsonText.object()
                .string("code", code)
                .string("message", message)
                .strings("evidenceRefs", evidenceRefs)
                .build();
    }
}
