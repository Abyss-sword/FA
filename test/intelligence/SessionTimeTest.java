package intelligence;

import model.TrainingSession;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionTimeTest {

    private TrainingSession session() {
        return new TrainingSession(LocalDate.of(2026, 3, 8));
    }

    @Test
    void durationUsesElapsedTimeAcrossDstWhenOffsetsPresent() {
        TrainingSession session = session();
        session.setLocalStartedAt("2026-03-08T01:30:00-05:00");
        session.setEndedAt("2026-03-08T03:30:00-04:00");
        assertEquals(60.0, SessionTime.durationMinutes(session), 1e-9);
        assertEquals(Duration.ofMinutes(60), SessionTime.duration(session).orElseThrow());
    }

    @Test
    void durationFallsBackToWallClockWithoutOffsets() {
        TrainingSession session = session();
        session.setLocalStartedAt("2026-03-08T18:00:00");
        session.setEndedAt("2026-03-08T19:30:00");
        assertEquals(90.0, SessionTime.durationMinutes(session), 1e-9);
    }

    @Test
    void offsetTextIsConvertedToSystemLocalTime() {
        ZonedDateTime source = ZonedDateTime.of(LocalDateTime.of(2026, 11, 28, 18, 30),
                ZoneId.of("Asia/Shanghai"));
        String text = source.toOffsetDateTime().toString();
        assertEquals(source.withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime(),
                SessionTime.parse(text).orElseThrow());
        assertTrue(SessionTime.parseInstant(text).isPresent());
    }

    @Test
    void localTextWithoutOffsetIsNotTreatedAsInstant() {
        assertTrue(SessionTime.parseInstant("2026-11-28T18:30:00").isEmpty());
        assertTrue(SessionTime.parse("2026-11-28T18:30:00").isPresent());
    }

    @Test
    void blankAndInvalidTimesAreUnknown() {
        assertTrue(SessionTime.parse(null).isEmpty());
        assertTrue(SessionTime.parse("  ").isEmpty());
        assertTrue(SessionTime.parse("not-a-time").isEmpty());
        assertTrue(SessionTime.parseInstant(null).isEmpty());
    }

    @Test
    void negativeDurationIsRejected() {
        TrainingSession session = session();
        session.setLocalStartedAt("2026-03-08T19:00:00");
        session.setEndedAt("2026-03-08T18:00:00");
        assertFalse(SessionTime.duration(session).isPresent());
    }
}
