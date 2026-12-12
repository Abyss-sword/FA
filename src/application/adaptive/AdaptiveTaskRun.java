package application.adaptive;

import java.time.Instant;

/** 应用内生命周期任务的运行记录：幂等、重试与可观测。 */
public record AdaptiveTaskRun(String taskKey, String profileId, String status, int attempts,
                              String lastStartedAt, String lastFinishedAt, String lastSuccessAt,
                              String lastError, String detailJson) {

    public static final String RUNNING = "RUNNING";
    public static final String SUCCESS = "SUCCESS";
    public static final String FAILED = "FAILED";
    public static final String CANCELED = "CANCELED";

    public AdaptiveTaskRun {
        taskKey = taskKey == null ? "" : taskKey.trim();
        profileId = profileId == null || profileId.isBlank() ? "default" : profileId;
        status = status == null ? "FAILED" : status.trim().toUpperCase(java.util.Locale.ROOT);
        attempts = Math.max(0, attempts);
        detailJson = detailJson == null || detailJson.isBlank() ? "{}" : detailJson;
    }

    public static AdaptiveTaskRun started(String taskKey, String profileId, int attempts) {
        return new AdaptiveTaskRun(taskKey, profileId, RUNNING, Math.max(1, attempts),
                Instant.now().toString(), null, null, null, "{}");
    }

    public boolean succeededOn(String isoDate) {
        return SUCCESS.equals(status) && lastSuccessAt != null && lastSuccessAt.startsWith(isoDate);
    }
}
