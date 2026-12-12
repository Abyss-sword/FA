package application.sync;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import util.SimpleJson;

/**
 * 同步记录的确定性 JSON 读写：Map 保持插入顺序，数字按类型稳定输出，
 * 不依赖第三方库；解析复用项目现有 {@link SimpleJson}。
 */
final class SyncJson {

    private SyncJson() {
    }

    static Map<String, Object> parseObject(String json, String what) {
        if (json == null || json.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, what + "为空");
        }
        Object parsed;
        try {
            parsed = SimpleJson.parse(json);
        } catch (RuntimeException e) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, what + "不是合法 JSON");
        }
        if (!(parsed instanceof Map<?, ?> raw)) {
            throw new SyncException(SyncException.Code.INVALID_RECORD, what + "不是 JSON 对象");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new SyncException(SyncException.Code.INVALID_RECORD, what + "含非字符串键");
            }
            result.put(key, entry.getValue());
        }
        return result;
    }

    static void requireKeys(Map<String, Object> map, String what, String... keys) {
        if (map == null) {
            throw invalid(what + "为空");
        }
        for (String key : keys) {
            if (!map.containsKey(key)) {
                throw invalid(what + "缺少字段：" + key);
            }
        }
    }

    static String requireString(Map<String, Object> map, String key, String what) {
        Object value = map.get(key);
        if (!(value instanceof String text)) {
            throw invalid(what + "." + key + " 不是字符串");
        }
        return text;
    }

    static String optionalString(Map<String, Object> map, String key, String what) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)) {
            throw invalid(what + "." + key + " 不是字符串");
        }
        return text.isBlank() ? null : text;
    }

    static int requireInt(Map<String, Object> map, String key, String what, int min, int max) {
        Object value = map.get(key);
        if (!(value instanceof Number number)) {
            throw invalid(what + "." + key + " 不是数字");
        }
        double raw = number.doubleValue();
        if (!Double.isFinite(raw) || raw != Math.rint(raw) || raw < min || raw > max) {
            throw invalid(what + "." + key + " 数值越界");
        }
        return (int) raw;
    }

    static Integer optionalInt(Map<String, Object> map, String key, String what, int min, int max) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        if (!(value instanceof Number number)) {
            throw invalid(what + "." + key + " 不是数字");
        }
        double raw = number.doubleValue();
        if (!Double.isFinite(raw) || raw != Math.rint(raw) || raw < min || raw > max) {
            throw invalid(what + "." + key + " 数值越界");
        }
        return (int) raw;
    }

    static long requireLong(Map<String, Object> map, String key, String what, long min, long max) {
        Object value = map.get(key);
        if (!(value instanceof Number number)) {
            throw invalid(what + "." + key + " 不是数字");
        }
        double raw = number.doubleValue();
        if (!Double.isFinite(raw) || raw != Math.rint(raw) || raw < min || raw > max) {
            throw invalid(what + "." + key + " 数值越界");
        }
        return (long) raw;
    }

    static Double optionalDouble(Map<String, Object> map, String key, String what) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        if (!(value instanceof Number number)) {
            throw invalid(what + "." + key + " 不是数字");
        }
        double raw = number.doubleValue();
        if (!Double.isFinite(raw)) {
            throw invalid(what + "." + key + " 不是有限数");
        }
        return raw;
    }

    static boolean requireBoolean(Map<String, Object> map, String key, String what) {
        Object value = map.get(key);
        if (!(value instanceof Boolean flag)) {
            throw invalid(what + "." + key + " 不是布尔值");
        }
        return flag;
    }

    static List<?> requireList(Map<String, Object> map, String key, String what) {
        Object value = map.get(key);
        if (!(value instanceof List<?> list)) {
            throw invalid(what + "." + key + " 不是数组");
        }
        return list;
    }

    static Map<String, Object> requireObject(Map<String, Object> map, String key, String what) {
        Object value = map.get(key);
        if (!(value instanceof Map<?, ?> raw)) {
            throw invalid(what + "." + key + " 不是对象");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String name)) {
                throw invalid(what + "." + key + " 含非字符串键");
            }
            result.put(name, entry.getValue());
        }
        return result;
    }

    static List<Map<String, Object>> objectList(List<?> list, String what) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> raw)) {
                throw invalid(what + " 含非对象元素");
            }
            Map<String, Object> object = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : raw.entrySet()) {
                if (!(entry.getKey() instanceof String name)) {
                    throw invalid(what + " 含非字符串键");
                }
                object.put(name, entry.getValue());
            }
            result.add(object);
        }
        return result;
    }

    /** 整数原样输出；非整数有限小数使用稳定十进制（不引入科学计数法以外的格式）。 */
    static Object number(double value) {
        if (Double.isFinite(value) && value == Math.rint(value) && Math.abs(value) < 1.0e15) {
            return (long) value;
        }
        return value;
    }

    static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    static String write(Object value) {
        StringBuilder out = new StringBuilder(256);
        append(out, value);
        return out.toString();
    }

    private static void append(StringBuilder out, Object value) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String text) {
            appendString(out, text);
        } else if (value instanceof Boolean flag) {
            out.append(flag ? "true" : "false");
        } else if (value instanceof Number number) {
            if (!Double.isFinite(number.doubleValue())) {
                throw invalid("JSON 数字必须有限");
            }
            out.append(number instanceof Double || number instanceof Float
                    ? Double.toString(number.doubleValue()) : number.toString());
        } else if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw invalid("JSON 键不是字符串");
                }
                if (!first) {
                    out.append(',');
                }
                first = false;
                appendString(out, key);
                out.append(':');
                append(out, entry.getValue());
            }
            out.append('}');
        } else if (value instanceof List<?> list) {
            out.append('[');
            boolean first = true;
            for (Object item : list) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                append(out, item);
            }
            out.append(']');
        } else {
            throw invalid("JSON 值类型不支持：" + value.getClass().getSimpleName());
        }
    }

    private static void appendString(StringBuilder out, String text) {
        out.append('"');
        for (int index = 0; index < text.length(); index++) {
            char c = text.charAt(index);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    private static SyncException invalid(String message) {
        return new SyncException(SyncException.Code.INVALID_RECORD, message);
    }
}
