package com.fitnessanalyzer.cloud.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fitnessanalyzer.cloud.web.ApiException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** 3.5-B 同步限流与开关默认值的纯单元测试（不依赖数据库）。 */
class SyncRateLimiterTest {

    @Test
    void defaultsAreDisabledAndContractLimitsAreEnforced() {
        SyncProperties properties = new SyncProperties();
        assertThat(properties.isEnabled()).isFalse();
        assertThat(properties.validatedMaxRecordsPerBatch()).isEqualTo(100);
        assertThat(properties.validatedMaxPayloadChars()).isEqualTo(262_144);
        assertThat(properties.validatedMaxRequestBytes()).isEqualTo(1_048_576L);
        assertThat(properties.validatedMaxChangesLimit()).isEqualTo(500);
        assertThat(properties.validatedDefaultChangesLimit()).isEqualTo(100);

        properties.setMaxRecordsPerBatch(101);
        assertThatThrownBy(properties::validatedMaxRecordsPerBatch)
                .isInstanceOf(IllegalStateException.class);
        properties.setMaxPayloadChars(262_145);
        assertThatThrownBy(properties::validatedMaxPayloadChars)
                .isInstanceOf(IllegalStateException.class);
        properties.setMaxChangesLimit(501);
        assertThatThrownBy(properties::validatedMaxChangesLimit)
                .isInstanceOf(IllegalStateException.class);
        properties.setDefaultChangesLimit(501);
        properties.setMaxChangesLimit(500);
        assertThatThrownBy(properties::validatedDefaultChangesLimit)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void fixedWindowRateLimitAllowsConfiguredBudgetThenReturns429() {
        SyncProperties properties = new SyncProperties();
        properties.setRateLimitPerMinute(3);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-07T08:00:00Z"));
        SyncRateLimiter limiter = new SyncRateLimiter(properties, clock);

        assertThatCode(() -> limiter.check("ws|device")).doesNotThrowAnyException();
        assertThatCode(() -> limiter.check("ws|device")).doesNotThrowAnyException();
        assertThatCode(() -> limiter.check("ws|device")).doesNotThrowAnyException();
        assertThatThrownBy(() -> limiter.check("ws|device"))
                .isInstanceOfSatisfying(ApiException.class, exception -> {
                    assertThat(exception.status().value()).isEqualTo(429);
                    assertThat(exception.code()).isEqualTo("rate_limited");
                });

        // 其他设备不受影响。
        assertThatCode(() -> limiter.check("ws|other-device")).doesNotThrowAnyException();

        // 进入下一分钟窗口后额度恢复。
        clock.advance(Duration.ofMinutes(1));
        assertThatCode(() -> limiter.check("ws|device")).doesNotThrowAnyException();
    }

    @Test
    void zeroLimitDisablesRateLimiting() {
        SyncProperties properties = new SyncProperties();
        properties.setRateLimitPerMinute(0);
        SyncRateLimiter limiter = new SyncRateLimiter(properties, Clock.fixed(
                Instant.parse("2026-12-07T08:00:00Z"), ZoneOffset.UTC));
        for (int index = 0; index < 500; index++) {
            assertThatCode(() -> limiter.check("ws|device")).doesNotThrowAnyException();
        }
    }

    private static final class MutableClock extends Clock {

        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
