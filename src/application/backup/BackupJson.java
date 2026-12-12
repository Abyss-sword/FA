package application.backup;

import java.util.List;
import java.util.Map;

import util.SimpleJson;

/**
 * 备份清单的最小 JSON 读写工具（不引入新依赖）。
 *
 * <p>只序列化 Map/List/String/Number/Boolean/null；解析复用 {@link SimpleJson}。
 * 不用于健康数据正文，只用于清单与配置。</p>
 */
final class BackupJson {

    private BackupJson() {
    }

    static Map<String, Object> parseObject(String text) {
        try {
            Object value = SimpleJson.parse(text);
            if (value instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> typed = (Map<String, Object>) map;
                return typed;
            }
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "清单不是 JSON 对象");
        } catch (BackupException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "清单 JSON 无法解析", e);
        }
    }

    static String stringify(Object value) {
        StringBuilder out = new StringBuilder(512);
        write(out, value);
        return out.toString();
    }

    private static void write(StringBuilder out, Object value) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String text) {
            quote(out, text);
        } else if (value instanceof Boolean flag) {
            out.append(flag ? "true" : "false");
        } else if (value instanceof Number number) {
            if (number instanceof Double d && (d.isNaN() || d.isInfinite())) {
                throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "JSON 数值非法");
            }
            out.append(number);
        } else if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) out.append(',');
                first = false;
                quote(out, String.valueOf(entry.getKey()));
                out.append(':');
                write(out, entry.getValue());
            }
            out.append('}');
        } else if (value instanceof List<?> list) {
            out.append('[');
            boolean first = true;
            for (Object item : list) {
                if (!first) out.append(',');
                first = false;
                write(out, item);
            }
            out.append(']');
        } else {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT,
                    "不支持的 JSON 值类型：" + value.getClass().getSimpleName());
        }
    }

    private static void quote(StringBuilder out, String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}

