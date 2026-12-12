package application.cloud.api;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import util.SimpleJson;

/** 容错的 JSON 字段读取（只读；解析失败由调用方决定错误分类）。 */
final class JsonValues {

    private JsonValues() {
    }

    static Map<String, Object> parseObject(String body) {
        Object parsed = SimpleJson.parse(body);
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("响应不是 JSON object");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, value) -> result.put(String.valueOf(key), value));
        return result;
    }

    static List<Map<String, Object>> parseObjectList(String body) {
        Object parsed = SimpleJson.parse(body);
        if (parsed instanceof List<?> list) {
            return objects(list);
        }
        if (parsed instanceof Map<?, ?> map) {
            Map<String, Object> object = new LinkedHashMap<>();
            map.forEach((key, value) -> object.put(String.valueOf(key), value));
            Object items = object.get("items");
            if (items instanceof List<?> list) {
                return objects(list);
            }
            Object data = object.get("data");
            if (data instanceof List<?> list) {
                return objects(list);
            }
        }
        throw new IllegalArgumentException("响应不是 JSON 数组或 {items:[...]}");
    }

    static List<Map<String, Object>> objects(List<?> list) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> object = new LinkedHashMap<>();
                map.forEach((key, value) -> object.put(String.valueOf(key), value));
                result.add(object);
            }
        }
        return result;
    }

    static String text(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value instanceof String text && !text.isBlank()) {
                return text;
            }
            if (value instanceof Number number) {
                return String.valueOf(number.longValue());
            }
        }
        return null;
    }

    static long number(Map<String, Object> map, long fallback, String... keys) {
        for (String key : keys) {
            Object value = map.get(key);
            if (value instanceof Number number) {
                return number.longValue();
            }
            if (value instanceof String text) {
                try {
                    return Long.parseLong(text.trim());
                } catch (NumberFormatException ignored) {
                    // 尝试下一个字段。
                }
            }
        }
        return fallback;
    }

    static Map<String, Object> rawMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((key, item) -> result.put(String.valueOf(key), item));
            return result;
        }
        return Map.of();
    }

    static Map<String, Object> raw(Map<String, Object> map) {
        return map == null ? Map.of() : java.util.Collections.unmodifiableMap(
                new LinkedHashMap<>(map));
    }
}
