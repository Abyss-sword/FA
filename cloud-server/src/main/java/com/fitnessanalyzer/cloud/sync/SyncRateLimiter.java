package com.fitnessanalyzer.cloud.sync;

import com.fitnessanalyzer.cloud.web.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 简单的按设备固定窗口限流（默认 60 次/分钟）。
 *
 * <p>边界：计数只在本进程内存中，多实例部署不共享、重启归零；固定窗口在窗口边界允许
 * 短时双倍突发。Lite 测试环境单实例运行，够用；生产多实例应换共享计数器（如 Redis）。</p>
 */
@Component
public class SyncRateLimiter {

    private final SyncProperties properties;
    private final Clock clock;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    @Autowired
    public SyncRateLimiter(SyncProperties properties) {
        this(properties, Clock.systemUTC());
    }

    SyncRateLimiter(SyncProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /** @throws ApiException 429 {@code rate_limited} when this device exceeded the window. */
    public void check(String key) {
        int limit = properties.validatedRateLimitPerMinute();
        if (limit <= 0) {
            return;
        }
        long minute = Instant.now(clock).getEpochSecond() / 60L;
        Window window = windows.compute(key,
                (ignored, previous) -> previous == null || previous.minute() != minute
                        ? new Window(minute, 1)
                        : new Window(minute, previous.count() + 1));
        if (windows.size() > 4_096) {
            windows.entrySet().removeIf(entry -> entry.getValue().minute() < minute - 1);
        }
        if (window.count() > limit) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, ApiException.RATE_LIMITED,
                    "Too many sync requests for this device; retry in the next minute");
        }
    }

    private record Window(long minute, int count) {
    }
}
