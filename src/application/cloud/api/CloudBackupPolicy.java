package application.cloud.api;

import java.util.LinkedHashMap;
import java.util.Map;

/** 保留策略（服务端默认/用户可改）。 */
public record CloudBackupPolicy(int maxVersions, int keepDays, long maxBytes) {

    public static CloudBackupPolicy from(Map<String, Object> json) {
        return new CloudBackupPolicy(
                (int) JsonValues.number(json, 10, "maxVersions"),
                (int) JsonValues.number(json, 90, "keepDays"),
                JsonValues.number(json, 1073741824L, "maxBytes"));
    }

    public Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("maxVersions", maxVersions);
        json.put("keepDays", keepDays);
        json.put("maxBytes", maxBytes);
        return json;
    }
}

