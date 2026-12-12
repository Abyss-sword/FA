package application.cloud.api;

import java.util.Objects;

/**
 * Cloud API 调用结果：成功携带解析后的值，失败携带 {@link CloudApiError}。
 * 客户端不会因 403/409/5xx/网络错误抛出异常。
 */
public final class CloudApiResult<T> {

    private final T value;
    private final CloudApiError error;
    private final int httpStatus;

    private CloudApiResult(T value, CloudApiError error, int httpStatus) {
        this.value = value;
        this.error = error;
        this.httpStatus = httpStatus;
    }

    public static <T> CloudApiResult<T> success(T value, int httpStatus) {
        return new CloudApiResult<>(value, null, httpStatus);
    }

    public static <T> CloudApiResult<T> failure(CloudApiError error) {
        Objects.requireNonNull(error, "error");
        return new CloudApiResult<>(null, error, error.httpStatus());
    }

    public boolean isSuccess() {
        return error == null;
    }

    public boolean isFailure() {
        return error != null;
    }

    public T value() {
        return value;
    }

    public CloudApiError error() {
        return error;
    }

    public int httpStatus() {
        return httpStatus;
    }

    /** 成功时要求非空值；失败或空值抛 IllegalStateException（仅编程错误）。 */
    public T requireValue() {
        if (error != null) {
            throw new IllegalStateException("Cloud API 调用失败: " + error.code());
        }
        if (value == null) {
            throw new IllegalStateException("Cloud API 响应为空");
        }
        return value;
    }

    @Override
    public String toString() {
        return isSuccess() ? "CloudApiResult{success, status=" + httpStatus + "}"
                : "CloudApiResult{" + error + "}";
    }
}
