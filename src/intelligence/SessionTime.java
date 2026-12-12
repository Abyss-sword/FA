package intelligence;

import model.TrainingSession;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.Optional;

/**
 * 会话时间解析（只读既有 ISO-8601 文本字段）：兼容本地/带偏移/带时区/Instant 表示。
 *
 * <p>只解析、不补造时间：缺失或非法返回 Optional.empty()，由调用方显式输出 TIME_UNKNOWN，
 * 绝不把“只有日期”的旧数据当成精确时刻，也不输出恢复百分比。
 */
public final class SessionTime {

    private SessionTime() {
    }

    /** 解析 ISO-8601 文本为本地时间（带偏移/时区的先转换到本机时区）。 */
    public static Optional<LocalDateTime> parse(String isoText) {
        if (isoText == null || isoText.isBlank()) {
            return Optional.empty();
        }
        String text = isoText.trim();
        try {
            return Optional.of(LocalDateTime.parse(text));
        } catch (DateTimeParseException ignored) {
            // 继续尝试带偏移/时区的表示
        }
        try {
            return Optional.of(OffsetDateTime.parse(text)
                    .atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime());
        } catch (DateTimeParseException ignored) {
            // 继续尝试 ZonedDateTime / Instant
        }
        try {
            return Optional.of(ZonedDateTime.parse(text)
                    .withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime());
        } catch (DateTimeParseException ignored) {
            // 继续尝试 Instant
        }
        try {
            return Optional.of(Instant.parse(text)
                    .atZone(ZoneId.systemDefault()).toLocalDateTime());
        } catch (DateTimeParseException ignored) {
            return Optional.empty();
        }
    }

    /**
     * 解析带偏移/时区的 ISO 文本为真实时刻；纯本地时间（无偏移）返回空，
     * 由墙钟口径兜底（不猜测时区，避免把本地时间当成某个时区的瞬间）。
     */
    public static Optional<Instant> parseInstant(String isoText) {
        if (isoText == null || isoText.isBlank()) {
            return Optional.empty();
        }
        String text = isoText.trim();
        try {
            return Optional.of(OffsetDateTime.parse(text).toInstant());
        } catch (DateTimeParseException ignored) {
            // 继续尝试 ZonedDateTime / Instant
        }
        try {
            return Optional.of(ZonedDateTime.parse(text).toInstant());
        } catch (DateTimeParseException ignored) {
            // 继续尝试 Instant
        }
        try {
            return Optional.of(Instant.parse(text));
        } catch (DateTimeParseException ignored) {
            return Optional.empty();
        }
    }

    public static Optional<LocalDateTime> startedAt(TrainingSession session) {
        return session == null ? Optional.empty() : parse(session.getLocalStartedAt());
    }

    public static Optional<LocalDateTime> endedAt(TrainingSession session) {
        return session == null ? Optional.empty() : parse(session.getEndedAt());
    }

    /**
     * 真实时长：优先用带时区偏移的真实时刻（跨夏令时也正确）；
     * 没有时区信息时退回本地墙钟差。开始/结束任一缺失或倒挂时返回空，不返回 0。
     */
    public static Optional<Duration> duration(TrainingSession session) {
        if (session == null) {
            return Optional.empty();
        }
        Optional<Instant> startInstant = parseInstant(session.getLocalStartedAt());
        Optional<Instant> endInstant = parseInstant(session.getEndedAt());
        if (startInstant.isPresent() && endInstant.isPresent()) {
            Duration duration = Duration.between(startInstant.get(), endInstant.get());
            return duration.isNegative() ? Optional.empty() : Optional.of(duration);
        }
        Optional<LocalDateTime> start = startedAt(session);
        Optional<LocalDateTime> end = endedAt(session);
        if (start.isEmpty() || end.isEmpty()) {
            return Optional.empty();
        }
        Duration duration = Duration.between(start.get(), end.get());
        return duration.isNegative() ? Optional.empty() : Optional.of(duration);
    }

    /** 会话时长（分钟）；未知返回 null。 */
    public static Double durationMinutes(TrainingSession session) {
        Optional<Duration> duration = duration(session);
        return duration.isEmpty() ? null : duration.get().toMinutes() + duration.get().toSecondsPart() / 60.0;
    }
}
