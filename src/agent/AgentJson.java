package agent;

import intelligence.JsonText;

import java.util.List;

/**
 * Agent 包内部的 JSON 拼装小工具：数组/对象字段复用 {@link JsonText}，保证：
 * <ul>
 *   <li>字段顺序稳定（便于测试与审计比对）；</li>
 *   <li>null 字段输出 JSON null，不用 0/空串冒充未知；</li>
 *   <li>不引入新的 JSON 依赖。</li>
 * </ul>
 */
final class AgentJson {

    private AgentJson() {
    }

    /** 把已序列化的 JSON 片段拼成数组。 */
    static String array(List<String> rawItems) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (String item : rawItems == null ? List.<String>of() : rawItems) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(item == null ? "null" : item);
        }
        return sb.append(']').toString();
    }

    /** 字符串数组（含 null 项）。 */
    static String stringArray(List<String> values) {
        return JsonText.stringArray(values);
    }

    /** 数字（Integer/Double 都按 JSON 数字；null 输出 null） */
    static String number(Number value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Integer || value instanceof Long) {
            return String.valueOf(value);
        }
        return JsonText.number(value.doubleValue());
    }

    /** 对象字段：raw 为已序列化 JSON。 */
    static String field(String name, String rawJson) {
        return JsonText.object().field(name, rawJson).build();
    }
}
