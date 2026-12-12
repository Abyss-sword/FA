package application.sync;

import application.cloud.api.CloudApiClient;
import application.cloud.api.CloudApiError;
import application.cloud.api.CloudApiErrorCode;
import application.cloud.api.CloudApiResult;
import java.util.List;

/**
 * 同步 API 门面：复用 {@link CloudApiClient} 的 401 刷新一次、设备键注入与 HTTP 超时语义，
 * 把云端失败统一映射为 {@link SyncException} 稳定错误码（不发散 CloudApiError 到 UI）。
 */
public final class CloudSyncClient {

    private final CloudApiClient api;
    private final String workspaceId;

    public CloudSyncClient(CloudApiClient api, String workspaceId) {
        if (api == null || workspaceId == null || workspaceId.isBlank()) {
            throw new SyncException(SyncException.Code.NOT_CONFIGURED, "同步客户端未配置");
        }
        this.api = api;
        this.workspaceId = workspaceId.trim();
    }

    public String workspaceId() {
        return workspaceId;
    }

    /** 设备键（同时作为 push 请求体 deviceId 与 X-Device-Key 头）。 */
    public String deviceId() {
        return api.deviceKey();
    }

    public CloudApiClient.SyncPushResponse push(String receiptId,
            List<CloudApiClient.SyncPushRecord> records) {
        String deviceId = deviceId();
        if (deviceId == null || deviceId.isBlank()) {
            throw new SyncException(SyncException.Code.NOT_CONFIGURED,
                    "本机设备键不可用，请先登录并登记设备");
        }
        CloudApiResult<CloudApiClient.SyncPushResponse> result = api.syncPush(workspaceId,
                new CloudApiClient.SyncPushRequest(receiptId, deviceId, records));
        return require(result, "push");
    }

    public CloudApiClient.SyncChangesPage changes(long afterSeq, int limit) {
        return require(api.syncChanges(workspaceId, afterSeq, limit), "changes");
    }

    public CloudApiClient.SyncAckResponse ack(long cursor) {
        return require(api.syncAck(workspaceId, cursor), "ack");
    }

    public CloudApiClient.SyncRemoteState state() {
        return require(api.syncState(workspaceId), "state");
    }

    private static <T> T require(CloudApiResult<T> result, String operation) {
        if (result == null) {
            throw new SyncException(SyncException.Code.INTERNAL, "同步 API 返回空结果：" + operation);
        }
        if (result.isSuccess()) {
            return result.value();
        }
        throw map(result.error(), operation);
    }

    /** 把 Cloud API 错误映射为同步错误码（problemCode 优先，HTTP 分类兜底）。 */
    public static SyncException map(CloudApiError error, String operation) {
        if (error == null) {
            return new SyncException(SyncException.Code.INTERNAL, "同步 API 失败：" + operation);
        }
        String problem = error.problemCode() == null ? "" : error.problemCode();
        SyncException.Code mapped = switch (problem) {
            case "sync_not_enabled" -> SyncException.Code.SYNC_NOT_ENABLED;
            case "device_not_active" -> SyncException.Code.DEVICE_REVOKED;
            case "receipt_mismatch" -> SyncException.Code.RECEIPT_MISMATCH;
            case "invalid_cursor" -> SyncException.Code.INVALID_CURSOR;
            case "invalid_record", "payload_too_large" -> SyncException.Code.INVALID_RECORD;
            case "too_many_records" -> SyncException.Code.INVALID_ARGUMENT;
            case "rate_limited" -> SyncException.Code.RATE_LIMITED;
            default -> switch (error.code()) {
                case UNAUTHORIZED -> SyncException.Code.NOT_SIGNED_IN;
                case FORBIDDEN -> SyncException.Code.NOT_SIGNED_IN;
                case NOT_FOUND -> SyncException.Code.NOT_CONFIGURED;
                case CONFLICT -> SyncException.Code.CONFLICT;
                case BAD_REQUEST -> SyncException.Code.INVALID_ARGUMENT;
                case RATE_LIMITED -> SyncException.Code.RATE_LIMITED;
                case SERVER_ERROR, SERVICE_UNAVAILABLE -> SyncException.Code.SERVER_ERROR;
                case NETWORK_ERROR -> SyncException.Code.NETWORK_ERROR;
                case INVALID_RESPONSE -> SyncException.Code.INVALID_RESPONSE;
                case TOKEN_STORE_UNAVAILABLE, CONFIGURATION -> SyncException.Code.NOT_SIGNED_IN;
            };
        };
        String message = operation + "：" + (error.message() == null || error.message().isBlank()
                ? String.valueOf(error.code()) : error.message());
        return new SyncException(mapped, message);
    }
}
