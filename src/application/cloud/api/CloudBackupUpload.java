package application.cloud.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 云备份上传会话（服务端响应投影）。 */
public record CloudBackupUpload(String uploadId, String backupId, String state, int chunkSize,
                                int expectedChunks, List<Integer> receivedChunks,
                                long bytesReceived, String expiresAt, long revision) {

    public CloudBackupUpload {
        receivedChunks = receivedChunks == null ? List.of() : List.copyOf(receivedChunks);
    }

    public static CloudBackupUpload from(Map<String, Object> json) {
        List<Integer> chunks = new ArrayList<>();
        Object raw = json.get("receivedChunks");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Number number) {
                    chunks.add(number.intValue());
                }
            }
        }
        return new CloudBackupUpload(
                text(json, "uploadId"),
                text(json, "backupId"),
                text(json, "state"),
                (int) JsonValues.number(json, 1048576, "chunkSize"),
                (int) JsonValues.number(json, 1, "expectedChunks"),
                chunks,
                JsonValues.number(json, 0, "bytesReceived"),
                text(json, "expiresAt"),
                JsonValues.number(json, 1, "revision"));
    }

    private static String text(Map<String, Object> json, String key) {
        String value = JsonValues.text(json, key);
        return value == null ? "" : value;
    }
}

