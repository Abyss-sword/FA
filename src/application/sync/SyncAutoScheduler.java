package application.sync;

import java.util.concurrent.TimeUnit;
import util.AppLog;

/**
 * 桌面自动同步调度（契约 §7）：启动后立即尝试一次，此后每 5 分钟重试；
 * 全部工作在独立 daemon 线程执行，绝不阻塞 JavaFX 主线程。
 *
 * <p>调度器本身不判断“是否启用”：{@link SyncTask#runOnce()} 内部读取本地开关，未启用时
 * 直接返回（不访问网络）。预期状态（未登录/未开放/网络不可用等）只记录日志，不弹 UI 错误；
 * 其他异常计入失败统计并继续下一轮。</p>
 */
public final class SyncAutoScheduler implements AutoCloseable {

    public static final long DEFAULT_INTERVAL_MS = TimeUnit.MINUTES.toMillis(5);
    /** 测试可用的最小间隔：避免 0/负数导致忙循环。 */
    public static final long MIN_INTERVAL_MS = 10L;

    /** 一次自动同步尝试；实现应快速返回，异常由调度器兜底。 */
    @FunctionalInterface
    public interface SyncTask {
        void runOnce() throws Exception;
    }

    /** 只读运行统计（UI/诊断）。 */
    public record Stats(int attempts, int completions, int failures, String lastError,
                        String lastAttemptAt) {
        public Stats {
            lastError = lastError == null ? "" : lastError;
            lastAttemptAt = lastAttemptAt == null ? "" : lastAttemptAt;
        }
    }

    private final SyncTask task;
    private final long intervalMs;
    private final Object lock = new Object();

    private volatile boolean running;
    private volatile boolean stopRequested;
    private Thread worker;
    private int attempts;
    private int completions;
    private int failures;
    private String lastError = "";
    private String lastAttemptAt = "";

    public SyncAutoScheduler(SyncTask task, long intervalMs) {
        if (task == null) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "自动同步任务不能为空");
        }
        this.task = task;
        this.intervalMs = Math.max(MIN_INTERVAL_MS, intervalMs);
    }

    public SyncAutoScheduler(SyncTask task) {
        this(task, DEFAULT_INTERVAL_MS);
    }

    /** 启动 daemon 线程；重复调用无副作用。 */
    public void start() {
        synchronized (lock) {
            if (running) {
                return;
            }
            stopRequested = false;
            running = true;
            worker = new Thread(this::loop, "fa-sync-auto");
            worker.setDaemon(true);
            worker.start();
        }
    }

    /** 唤醒调度线程立即执行一次（保存训练/日程后可调用）；非阻塞。 */
    public void wake() {
        synchronized (lock) {
            lock.notifyAll();
        }
    }

    public boolean running() {
        return running;
    }

    public long intervalMs() {
        return intervalMs;
    }

    public Stats stats() {
        synchronized (lock) {
            return new Stats(attempts, completions, failures, lastError, lastAttemptAt);
        }
    }

    private void loop() {
        while (!stopRequested) {
            runOnce();
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(intervalMs);
            synchronized (lock) {
                while (!stopRequested) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        break;
                    }
                    try {
                        TimeUnit.NANOSECONDS.timedWait(lock,
                                Math.min(remaining, TimeUnit.SECONDS.toNanos(1)));
                    } catch (InterruptedException interrupted) {
                        if (stopRequested) {
                            return;
                        }
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }
    }

    private void runOnce() {
        String now = java.time.Instant.now().toString();
        try {
            task.runOnce();
            synchronized (lock) {
                attempts++;
                completions++;
                lastAttemptAt = now;
            }
        } catch (SyncException expected) {
            boolean quiet = expected.expectedState()
                    || expected.code() == SyncException.Code.NETWORK_ERROR;
            synchronized (lock) {
                attempts++;
                lastAttemptAt = now;
                if (!quiet) {
                    failures++;
                    lastError = expected.code().name();
                }
            }
            if (!quiet) {
                AppLog.warn("自动同步失败：" + expected.getMessage());
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            synchronized (lock) {
                attempts++;
                lastError = "INTERRUPTED";
                lastAttemptAt = now;
            }
        } catch (Exception failure) {
            synchronized (lock) {
                attempts++;
                failures++;
                lastError = failure.getClass().getSimpleName();
                lastAttemptAt = now;
            }
            AppLog.warn("自动同步异常：" + failure.getMessage());
        }
    }

    /** 停止调度线程并等待退出（最多 2 秒），可重复调用。 */
    @Override
    public void close() {
        Thread currentWorker;
        synchronized (lock) {
            stopRequested = true;
            running = false;
            currentWorker = worker;
            lock.notifyAll();
        }
        if (currentWorker != null && currentWorker != Thread.currentThread()) {
            currentWorker.interrupt();
            try {
                currentWorker.join(2000L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        worker = null;
    }
}
