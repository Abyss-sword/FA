package application.backup;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 备份范围声明（3.5-A）。
 *
 * <p>训练/饮食/身体/目标/专业决策属于基础范围（BASE），不可关闭；照片、AI 聊天、
 * Agent 长期记忆属于敏感可选项，必须用户显式授权。范围决定快照副本上的表级过滤与
 * 外部文件收集，绝不通过目录排除规则隐式推导。</p>
 */
public record BackupScope(boolean photos, boolean aiChat, boolean agentMemory) {

    /** 仅基础范围（不含照片、AI 聊天、Agent 记忆）。 */
    public static final BackupScope BASE = new BackupScope(false, false, false);

    /** 允许出现在公开清单 scope 中的全部键。 */
    private static final String[] KEYS = {
            "training", "diet", "body", "goals", "decisions",
            "photos", "aiChat", "agentMemory"
    };

    public static BackupScope of(boolean photos, boolean aiChat, boolean agentMemory) {
        return new BackupScope(photos, aiChat, agentMemory);
    }

    /** 是否包含任意可选敏感数据。 */
    public boolean hasOptionalSensitiveData() {
        return photos || aiChat || agentMemory;
    }

    /** 人类可读的中文摘要（不含健康内容，仅类型）。 */
    public String summaryZh() {
        StringBuilder text = new StringBuilder("训练、饮食、身体、目标、专业决策");
        if (photos) text.append("、进度照片");
        if (aiChat) text.append("、AI 聊天");
        if (agentMemory) text.append("、Agent 记忆");
        return text.toString();
    }

    /** 服务端公开清单只看到布尔标志，不包含任何健康内容。 */
    public Map<String, Object> toPublicJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("training", true);
        json.put("diet", true);
        json.put("body", true);
        json.put("goals", true);
        json.put("decisions", true);
        json.put("photos", photos);
        json.put("aiChat", aiChat);
        json.put("agentMemory", agentMemory);
        return json;
    }

    /** 严格解析：拒绝未知键、非布尔值；基础范围键必须为 true。 */
    public static BackupScope fromPublicJson(Map<String, Object> json) {
        if (json == null || json.isEmpty()) {
            throw new BackupException(BackupException.Code.SCOPE_INVALID, "备份范围为空");
        }
        for (String key : json.keySet()) {
            boolean allowed = false;
            for (String candidate : KEYS) {
                if (candidate.equals(key)) {
                    allowed = true;
                    break;
                }
            }
            if (!allowed) {
                throw new BackupException(BackupException.Code.SCOPE_INVALID,
                        "备份范围包含未知项：" + key);
            }
        }
        for (String required : new String[] {"training", "diet", "body", "goals", "decisions"}) {
            Object value = json.get(required);
            if (!Boolean.TRUE.equals(value)) {
                throw new BackupException(BackupException.Code.SCOPE_INVALID,
                        "基础备份范围不可关闭：" + required);
            }
        }
        return new BackupScope(readBoolean(json, "photos"), readBoolean(json, "aiChat"),
                readBoolean(json, "agentMemory"));
    }

    private static boolean readBoolean(Map<String, Object> json, String key) {
        Object value = json.get(key);
        if (value == null) {
            return false;
        }
        if (!(value instanceof Boolean flag)) {
            throw new BackupException(BackupException.Code.SCOPE_INVALID,
                    "备份范围项必须是布尔值：" + key);
        }
        return flag;
    }
}

