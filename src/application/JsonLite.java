package application;

import java.util.List;
import java.util.Map;

/**
 * M2 应用层 JSON 工具：递归序列化 SimpleJson 解析结果（Map/List/String/Number/Boolean/null）。
 *
 * <p>解析统一走 {@code util.SimpleJson}，输出保持字段顺序（LinkedHashMap）与数值精度；
 * 空字符串/空集合原样保留，不用 0 冒充未知。
 */
public final class JsonLite {

    private JsonLite() {
    }

    public static String write(Object value) {
        StringBuilder sb = new StringBuilder();
        append(sb, value);
        return sb.toString();
    }

    private static void append(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String text) {
            appendString(sb, text);
        } else if (value instanceof Boolean bool) {
            sb.append(bool);
        } else if (value instanceof Number number) {
            appendNumber(sb, number);
        } else if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                appendString(sb, String.valueOf(entry.getKey()));
                sb.append(':');
                append(sb, entry.getValue());
            }
            sb.append('}');
        } else if (value instanceof List<?> list) {
            sb.append('[');
            boolean first = true;
            for (Object item : list) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                append(sb, item);
            }
            sb.append(']');
        } else {
            appendString(sb, String.valueOf(value));
        }
    }

    private static void appendNumber(StringBuilder sb, Number number) {
        double d = number.doubleValue();
        if (!Double.isFinite(d)) {
            sb.append("null");
            return;
        }
        if (d == Math.rint(d) && Math.abs(d) < 1e15) {
            sb.append((long) d);
        } else {
            sb.append(java.math.BigDecimal.valueOf(d).stripTrailingZeros().toPlainString());
        }
    }

    private static void appendString(StringBuilder sb, String text) {
        sb.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 32) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}