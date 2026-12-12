package app;

import util.AppLog;
import util.StoragePaths;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Path;

/**
 * 单实例保护：同一数据目录只允许一个 FitnessAnalyzer 进程运行。
 * <p>应用关闭到托盘后进程仍在运行，如果没有这个锁，用户再次启动就会不断新增托盘图标。</p>
 *
 * <p>锁文件固定在<b>数据根目录</b>（{@code <root>/app.lock}），覆盖该根下的所有工作区；
 * 工作区切换的安全重启会先调用 {@link #release()} 释放根级锁，自动重启线程等待锁真正释放后
 * 再启动新进程，避免新旧进程同时持有同一根目录。</p>
 */
public final class SingleInstanceGuard {

    private static final String LOCK_FILE_NAME = "app.lock";

    private static FileChannel channel;
    private static FileLock lock;

    private SingleInstanceGuard() {
    }

    public static synchronized boolean acquire() {
        if (lock != null && lock.isValid()) {
            return true;
        }
        try {
            File file = lockFile().toFile();
            channel = new RandomAccessFile(file, "rw").getChannel();
            lock = channel.tryLock();
            if (lock == null) {
                AppLog.warn("检测到已有 FitnessAnalyzer 实例在运行");
                closeQuietly(channel);
                channel = null;
                return false;
            }
            return true;
        } catch (Exception ex) {
            // 锁不可用时宁可允许启动，也不要让应用完全无法打开
            AppLog.warn("单实例锁初始化失败：" + ex.getMessage());
            return true;
        }
    }

    /** 释放根级单实例锁；幂等。切换工作区/正常退出时必须调用，否则自动重启的新进程会被旧锁挡住。 */
    public static synchronized void release() {
        try {
            if (lock != null && lock.isValid()) {
                lock.release();
            }
        } catch (Exception ex) {
            AppLog.warn("释放单实例锁失败：" + ex.getMessage());
        } finally {
            lock = null;
            closeQuietly(channel);
            channel = null;
        }
    }

    /** 当前 JVM 是否仍持有根级单实例锁。 */
    public static synchronized boolean isHeld() {
        return lock != null && lock.isValid();
    }

    /** 等待当前 JVM 释放根级锁（安全重启时供自动重启线程使用）。 */
    public static boolean awaitReleased(long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        while (System.currentTimeMillis() < deadline) {
            if (!isHeld()) {
                return true;
            }
            sleepQuietly(50L);
        }
        return !isHeld();
    }

    /**
     * 等待根目录锁文件真正可被新进程锁定。
     *
     * <p>旧进程调用 {@link #release()} 后，操作系统锁可能短暂未生效；自动重启线程用本方法
     * 探测成功后再启动新进程，保证“旧进程退出后才启动”。</p>
     */
    public static boolean awaitLockFileReleasable(long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        while (System.currentTimeMillis() < deadline) {
            if (isHeld()) {
                sleepQuietly(50L);
                continue;
            }
            try (RandomAccessFile file = new RandomAccessFile(lockFile().toFile(), "rw");
                 FileChannel probeChannel = file.getChannel()) {
                FileLock probe = probeChannel.tryLock();
                if (probe != null) {
                    probe.release();
                    return true;
                }
            } catch (Exception ignored) {
                // 继续重试：旧进程可能仍在关闭中
            }
            sleepQuietly(50L);
        }
        return false;
    }

    /** 根级锁文件路径（数据根目录，而不是某个工作区目录）。 */
    public static Path lockFile() {
        return StoragePaths.dataDir().resolve(LOCK_FILE_NAME);
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(FileChannel target) {
        if (target == null) {
            return;
        }
        try {
            target.close();
        } catch (Exception ignored) {
            // 关闭失败不覆盖原异常
        }
    }
}
