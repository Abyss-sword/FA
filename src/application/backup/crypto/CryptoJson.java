package application.backup.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import util.SimpleJson;

/**
 * 备份加密包的内部 JSON 读写工具。
 *
 * <p>解析复用项目现有的 {@link SimpleJson}（无第三方依赖）；本类只补充写出、严格字段校验和
 * UTF-8 严格解码。所有错误统一转换为 {@link BackupCryptoException}，消息只包含字段名，
 * 不包含字段值（避免把密钥/密文带进日志）。</p>
 */
final class CryptoJson {

    private CryptoJson() {
    }

    static Map<String, Object> parseObject(byte[] utf8, int maxBytes) {
        if (utf8 == null || utf8.length == 0 || utf8.length > maxBytes) {
            throw corrupt("JSON 大小无效");
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(utf8))
                    .toString();
        } catch (CharacterCodingException e) {
            throw corrupt("JSON 不是合法的 UTF-8");
        }
        Object value;
        try {
            value = SimpleJson.parse(text);
        } catch (IllegalArgumentException e) {
            throw corrupt("JSON 解析失败");
        }
        if (!(value instanceof Map<?, ?> raw)) {
            throw corrupt("JSON 根节点不是对象");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw corrupt("JSON 键不是字符串");
            }
            result.put(key, entry.getValue());
        }
        return result;
    }

    static void requireExactKeys(Map<String, Object> map, Set<String> expected) {
        if (map == null || !map.keySet().equals(expected)) {
            throw corrupt("JSON 字段集合不匹配");
        }
    }

    static Map<String, Object> requireObject(Map<String, Object> map, String key) {
        return objectOf(map.get(key), key);
    }

    static Map<String, Object> objectOf(Object value, String field) {
        if (!(value instanceof Map<?, ?> raw)) {
            throw corrupt(field + " 不是对象");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String name)) {
                throw corrupt(field + " 含非字符串键");
            }
            result.put(name, entry.getValue());
        }
        return result;
    }

    static List<?> requireList(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof List<?> list)) {
            throw corrupt(key + " 不是数组");
        }
        return list;
    }

    static String requireString(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof String text)) {
            throw corrupt(key + " 不是字符串");
        }
        return text;
    }

    static int requireInt(Map<String, Object> map, String key, int min, int max) {
        long value = requireLong(map, key, min, max);
        return (int) value;
    }

    static long requireLong(Map<String, Object> map, String key, long min, long max) {
        Object raw = map.get(key);
        if (!(raw instanceof Number number)) {
            throw corrupt(key + " 不是数字");
        }
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value != Math.rint(value) || value < min || value > max) {
            throw corrupt(key + " 数值越界");
        }
        return (long) value;
    }

    static Instant requireInstant(Map<String, Object> map, String key) {
        String text = requireString(map, key);
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            throw corrupt(key + " 不是合法的 ISO-8601 时间");
        }
    }

    /** 确定性 JSON 写出：Map 保持插入顺序，仅支持本包用到的 String/Number/Boolean/Map/List/null。 */
    static String write(Object value) {
        StringBuilder out = new StringBuilder(256);
        appendValue(out, value);
        return out.toString();
    }

    private static void appendValue(StringBuilder out, Object value) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String text) {
            appendString(out, text);
        } else if (value instanceof Boolean flag) {
            out.append(flag ? "true" : "false");
        } else if (value instanceof Number number) {
            out.append(number.toString());
        } else if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalStateException("JSON 键不是字符串");
                }
                if (!first) {
                    out.append(',');
                }
                first = false;
                appendString(out, key);
                out.append(':');
                appendValue(out, entry.getValue());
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
                appendValue(out, item);
            }
            out.append(']');
        } else {
            throw new IllegalStateException("JSON 值类型不支持");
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
                        out.append("\\u");
                        appendHex4(out, c);
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    private static void appendHex4(StringBuilder out, char c) {
        char[] hex = "0123456789abcdef".toCharArray();
        out.append(hex[(c >>> 12) & 0x0F]);
        out.append(hex[(c >>> 8) & 0x0F]);
        out.append(hex[(c >>> 4) & 0x0F]);
        out.append(hex[c & 0x0F]);
    }

    private static BackupCryptoException corrupt(String message) {
        return new BackupCryptoException(BackupCryptoException.Code.CORRUPT_CONTAINER, message);
    }
}
