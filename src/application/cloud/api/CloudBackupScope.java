package application.cloud.api;

import java.util.LinkedHashMap;
import java.util.Map;

/** 云备份公开范围（与桌面 BackupScope 的公开 JSON 对齐，不含健康内容）。 */
public record CloudBackupScope(boolean training, boolean diet, boolean body, boolean goals,
                               boolean decisions, boolean photos, boolean aiChat,
                               boolean agentMemory) {

    public static CloudBackupScope from(Map<String, Object> json) {
        return new CloudBackupScope(
                bool(json, "training"), bool(json, "diet"), bool(json, "body"),
                bool(json, "goals"), bool(json, "decisions"), bool(json, "photos"),
                bool(json, "aiChat"), bool(json, "agentMemory"));
    }

    public Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("training", training);
        json.put("diet", diet);
        json.put("body", body);
        json.put("goals", goals);
        json.put("decisions", decisions);
        json.put("photos", photos);
        json.put("aiChat", aiChat);
        json.put("agentMemory", agentMemory);
        return json;
    }

    private static boolean bool(Map<String, Object> json, String key) {
        return Boolean.TRUE.equals(json.get(key));
    }
}

