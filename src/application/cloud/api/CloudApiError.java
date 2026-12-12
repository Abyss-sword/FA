package application.cloud.api;

import java.util.Objects;

/**
 * Cloud API 失败详情。
 *
 * <p>不包含请求头/令牌；{@code message} 只保留服务端稳定错误文本（截断），
 * 供 UI 展示或日志分类使用。</p>
 */
public record CloudApiError(CloudApiErrorCode code, int httpStatus, String problemCode,
                            String message, String requestId) {

    public CloudApiError {
        Objects.requireNonNull(code, "code");
        message = message == null ? "" : message;
        if (message.length() > 300) {
            message = message.substring(0, 300);
        }
        problemCode = problemCode == null || problemCode.isBlank() ? null : problemCode;
        requestId = requestId == null || requestId.isBlank() ? null : requestId;
    }

    @Override
    public String toString() {
        return "CloudApiError{code=" + code + ", httpStatus=" + httpStatus
                + ", problemCode=" + problemCode + ", requestId=" + requestId + "}";
    }
}
