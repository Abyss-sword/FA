package application.cloud.api;

import java.util.LinkedHashMap;
import java.util.Map;

/** 创建上传会话请求：clientBackupId + 公开清单。 */
public record CloudBackupCreateRequest(String clientBackupId, Map<String, Object> manifest) {

    public CloudBackupCreateRequest {
        if (clientBackupId == null || clientBackupId.isBlank()) {
            throw new IllegalArgumentException("clientBackupId 不能为空");
        }
        manifest = manifest == null ? Map.of() : Map.copyOf(manifest);
    }

    public String toJson() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientBackupId", clientBackupId);
        body.put("manifest", manifest);
        return JsonText.object(body);
    }
}

