package application.backup;

import java.util.concurrent.atomic.AtomicBoolean;

/** 可取消信号；备份/上传/恢复在阶段边界与分块边界检查。 */
public final class CancellationToken {

    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    public void cancel() {
        cancelled.set(true);
    }

    public boolean isCancelled() {
        return cancelled.get();
    }

    public void throwIfCancelled() {
        if (cancelled.get()) {
            throw new BackupException(BackupException.Code.CANCELLED, "操作已取消");
        }
    }

    public static CancellationToken never() {
        return new CancellationToken();
    }
}

