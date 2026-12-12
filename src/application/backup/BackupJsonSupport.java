package application.backup;

import java.util.List;
import java.util.Map;

/** 清单解析的类型辅助（失败统一抛 INTEGRITY_FAILED，不回显内容）。 */
final class BackupJsonSupport {

    private BackupJsonSupport() {
    }

    static String text(Map<String, Object> json, String key) {
        Object value = json.get(key);
        return value == null ? "" : String.valueOf(value);
    }

    static Map<String, Object> object(Map<String, Object> json, String key) {
        Object value = json.get(key);
        if (value instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) map;
            return typed;
        }
        return Map.of();
    }

    static List<?> array(Map<String, Object> json, String key) {
        Object value = json.get(key);
        return value instanceof List<?> list ? list : List.of();
    }

    static int integer(Map<String, Object> json, String key) {
        return Math.toIntExact(longValue(json.get(key)));
    }

    static long longValue(Map<String, Object> json, String key) {
        return longValue(json.get(key));
    }

    static long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text) {
            try {
                return Long.parseLong(text.trim());
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "清单数值非法");
    }

    static boolean bool(Map<String, Object> json, String key) {
        return Boolean.TRUE.equals(json.get(key));
    }
}

