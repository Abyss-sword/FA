package sync;

import application.sync.SyncAutoScheduler;
import application.sync.SyncException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 契约 §7：自动同步不阻塞主线程；启动即尝试、周期重试，预期状态静默，异常不终止调度。 */
class SyncAutoSchedulerTest {

    @Test
    void defaultIntervalIsFiveMinutes() {
        SyncAutoScheduler scheduler = new SyncAutoScheduler(() -> { });
        assertEquals(300_000L, scheduler.intervalMs());
        assertFalse(scheduler.running());
    }

    @Test
    void runsAtStartupAndPeriodicallyUntilClosed() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        SyncAutoScheduler scheduler = new SyncAutoScheduler(runs::incrementAndGet, 25L);
        scheduler.start();
        try {
            long deadline = System.currentTimeMillis() + 3000L;
            while (runs.get() < 2 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            assertTrue(runs.get() >= 2, "启动后应立即执行并周期重试，实际 runs=" + runs.get());
            assertTrue(scheduler.running());
            assertTrue(scheduler.stats().completions() >= 2);
            assertEquals(0, scheduler.stats().failures());
        } finally {
            scheduler.close();
        }
        assertFalse(scheduler.running());
        int afterClose = runs.get();
        Thread.sleep(80L);
        assertEquals(afterClose, runs.get(), "close 后不得继续调度");
    }

    @Test
    void expectedStateIsQuietAndUnexpectedFailureIsCountedWithoutStopping() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        SyncAutoScheduler scheduler = new SyncAutoScheduler(() -> {
            int run = runs.incrementAndGet();
            if (run <= 2) {
                throw new SyncException(SyncException.Code.NOT_SIGNED_IN, "未登录");
            }
            if (run == 3) {
                throw new IllegalStateException("boom");
            }
        }, 20L);
        scheduler.start();
        try {
            long deadline = System.currentTimeMillis() + 3000L;
            while (scheduler.stats().failures() == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            assertEquals(1, scheduler.stats().failures(),
                    "未登录属预期状态不计数；内部异常必须计数一次");
            assertTrue(runs.get() >= 3);
            assertTrue(scheduler.running(), "单次异常不能终止调度");
        } finally {
            scheduler.close();
        }
    }

    @Test
    void invalidArgumentsAreRejected() {
        assertThrows(SyncException.class, () -> new SyncAutoScheduler(null, 100L));
        SyncAutoScheduler scheduler = new SyncAutoScheduler(() -> { }, 0L);
        assertEquals(SyncAutoScheduler.MIN_INTERVAL_MS, scheduler.intervalMs());
    }
}
