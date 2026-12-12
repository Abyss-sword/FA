package intelligence;

import java.math.BigDecimal;
import java.util.Collection;

/**
 * 手写 JSON 输出工具：只负责序列化，解析统一走 {@link util.SimpleJson}（不引入新依赖）。
 *
 * <p>字段顺序固定、数值去掉无意义的尾零，便于测试与审计；null/NaN/无穷一律输出 JSON null，
 * 不用 0 冒充不可计算值。
 */
public final class JsonText {

    private static final char BACKSLASH = (char) 92;

    private JsonText() {
    }

    /** 字符串字面量；null 输出 JSON null。 */
    public static String quote(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == BACKSLASH) {
                sb.append(BACKSLASH).append(c);
            } else if (c < 32) {
                sb.append(BACKSLASH).append('u');
                String hex = Integer.toHexString(c);
                for (int pad = hex.length(); pad < 4; pad++) {
                    sb.append('0');
                }
                sb.append(hex);
            } else {
                sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    /** 数字字面量；null/NaN/无穷输出 null（不可计算不写 0）。 */
    public static String number(Double value) {
        if (value == null || !Double.isFinite(value)) {
            return "null";
        }
        if (value == 0.0) {
            return "0";
        }
        BigDecimal decimal = BigDecimal.valueOf(value).stripTrailingZeros();
        String text = decimal.toPlainString();
        return text.isEmpty() ? "0" : text;
    }

    public static String number(double value) {
        return number(Double.valueOf(value));
    }

    public static String bool(boolean value) {
        return value ? "true" : "false";
    }

    /** 字符串数组；null 集合输出空数组。 */
    public static String stringArray(Collection<String> values) {
        if (values == null) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (String value : values) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(quote(value));
        }
        return sb.append(']').toString();
    }

    /** 对象构造器：raw 值由调用方保证是合法 JSON。 */
    public static ObjectBuilder object() {
        return new ObjectBuilder();
    }

    /** 简单对象构造器，保持字段顺序，便于快照与测试。 */
    public static final class ObjectBuilder {
        private final StringBuilder sb = new StringBuilder("{");
        private boolean empty = true;

        private ObjectBuilder() {
        }

        public ObjectBuilder field(String name, String rawJson) {
            if (!empty) {
                sb.append(',');
            }
            empty = false;
            sb.append(quote(name)).append(':').append(rawJson == null ? "null" : rawJson);
            return this;
        }

        public ObjectBuilder string(String name, String value) {
            return field(name, quote(value));
        }

        public ObjectBuilder number(String name, Double value) {
            return field(name, JsonText.number(value));
        }

        public ObjectBuilder number(String name, double value) {
            return field(name, JsonText.number(value));
        }

        public ObjectBuilder bool(String name, boolean value) {
            return field(name, JsonText.bool(value));
        }

        public ObjectBuilder strings(String name, Collection<String> values) {
            return field(name, JsonText.stringArray(values));
        }

        public String build() {
            return sb.append('}').toString();
        }
    }
}
