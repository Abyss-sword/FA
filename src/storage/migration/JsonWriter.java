package storage.migration;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 迁移与报告使用的极简 JSON 序列化器（无第三方依赖）。
 *
 * <p>只提供迁移需要的写出能力：对象/数组/字符串/数值/布尔/null。
 * 字符串按 JSON 规范转义，{@code NaN}/无穷大写成 null（未知值不伪造数字）。
 * 输出是 {@link util.SimpleJson} 能解析的普通 JSON 子集，测试与人工排查都可复用。</p>
 */
final class JsonWriter {

    /** 反斜杠字符码；源码里不直接写转义字面量，避免多处转义出错。 */
    private static final char BACKSLASH = (char) 92;
    /** 双引号字符码。 */
    private static final char QUOTE = (char) 34;

    private final StringBuilder out = new StringBuilder();
    private final Deque<Boolean> firstElement = new ArrayDeque<>();
    private boolean afterName;

    JsonWriter beginObject() {
        prepareValue();
        out.append("{");
        firstElement.push(Boolean.TRUE);
        return this;
    }

    JsonWriter endObject() {
        return close("}");
    }

    JsonWriter beginArray() {
        prepareValue();
        out.append("[");
        firstElement.push(Boolean.TRUE);
        return this;
    }

    JsonWriter endArray() {
        return close("]");
    }

    /** 写对象字段名；后面必须紧跟一个值。 */
    JsonWriter name(String name) {
        if (name == null) {
            throw new IllegalArgumentException("json 字段名不能为 null");
        }
        prepareValue();
        writeString(name);
        out.append(":");
        afterName = true;
        return this;
    }

    JsonWriter value(String value) {
        prepareValue();
        if (value == null) {
            out.append("null");
        } else {
            writeString(value);
        }
        return this;
    }

    JsonWriter value(long value) {
        prepareValue();
        out.append(value);
        return this;
    }

    JsonWriter value(int value) {
        return value((long) value);
    }

    JsonWriter value(double value) {
        prepareValue();
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            out.append("null");
        } else {
            out.append(value);
        }
        return this;
    }

    /** 写可空数值；null 写成 JSON null，未知值不伪造为 0。 */
    JsonWriter value(Number value) {
        prepareValue();
        if (value == null) {
            out.append("null");
        } else {
            out.append(value);
        }
        return this;
    }

    JsonWriter value(boolean value) {
        prepareValue();
        out.append(value ? "true" : "false");
        return this;
    }

    JsonWriter nullValue() {
        prepareValue();
        out.append("null");
        return this;
    }

    /** 结束序列化并返回 JSON 文本；结构未闭合时抛 IllegalStateException。 */
    String finish() {
        if (!firstElement.isEmpty()) {
            throw new IllegalStateException("json 结构未闭合");
        }
        return out.toString();
    }

    private JsonWriter close(String bracket) {
        if (firstElement.isEmpty()) {
            throw new IllegalStateException("json 结构闭合不匹配");
        }
        firstElement.pop();
        out.append(bracket);
        return this;
    }

    private void prepareValue() {
        if (afterName) {
            afterName = false;
            return;
        }
        if (firstElement.isEmpty()) {
            return;
        }
        Boolean first = firstElement.pop();
        if (!first.booleanValue()) {
            out.append(",");
        }
        firstElement.push(Boolean.FALSE);
    }

    private void writeString(String value) {
        out.append(QUOTE);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == QUOTE) {
                out.append(BACKSLASH).append(QUOTE);
            } else if (c == BACKSLASH) {
                out.append(BACKSLASH).append(BACKSLASH);
            } else if (c == (char) 10) {
                out.append(BACKSLASH).append("n");
            } else if (c == (char) 13) {
                out.append(BACKSLASH).append("r");
            } else if (c == (char) 9) {
                out.append(BACKSLASH).append("t");
            } else if (c < (char) 32) {
                out.append(BACKSLASH).append("u");
                String hex = Integer.toHexString(c);
                for (int pad = hex.length(); pad < 4; pad++) {
                    out.append("0");
                }
                out.append(hex);
            } else {
                out.append(c);
            }
        }
        out.append(QUOTE);
    }
}
