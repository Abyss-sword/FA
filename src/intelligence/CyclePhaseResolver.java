package intelligence;

import java.time.LocalDate;

/** 周期阶段：从周期名称/焦点与当前周次得到真实阶段，供进阶参数使用。 */
public final class CyclePhaseResolver {

    public record PhaseContext(String phase, int weekIndex, int weeks, String reason) {
    }

    private CyclePhaseResolver() {
    }

    public static PhaseContext resolve(String name, String focus, int weeks,
                                       LocalDate startDate, LocalDate today) {
        LocalDate reference = today == null ? LocalDate.now() : today;
        int weekIndex = 1;
        if (startDate != null && !reference.isBefore(startDate)) {
            weekIndex = (int) ((reference.toEpochDay() - startDate.toEpochDay()) / 7) + 1;
        }
        weekIndex = Math.max(1, Math.min(Math.max(1, weeks), weekIndex));
        String text = ((name == null ? "" : name) + " " + (focus == null ? "" : focus))
                .toLowerCase(java.util.Locale.ROOT);
        if (text.contains("减载") || text.contains("deload") || text.contains("taper")) {
            return new PhaseContext("DELOAD", weekIndex, weeks,
                    "CYCLE_WEEK_" + weekIndex + "_OF_" + weeks);
        }
        return new PhaseContext(null, weekIndex, weeks,
                "CYCLE_WEEK_" + weekIndex + "_OF_" + weeks);
    }
}
