package service;

import model.TrainingPlan;
import model.TrainingSession;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 训练日历 / 负荷分析：按月统计训练天数与训练量，并提供 7 天急性负荷、
 * 28 天慢性负荷与 ACWR（急性/慢性比）估计。
 *
 * <p>无训练时长数据，负荷以训练量（重量×次数，kg）作为代理指标。
 */
public final class TrainingCalendarService {

    public record DayStat(LocalDate date, int sessions, double volume) {

        public boolean trained() {
            return sessions > 0;
        }
    }

    public record LoadSummary(double acute, double chronicWeekly, double acwr) {

        public String levelKey() {
            if (acwr <= 0) {
                return "calendar.load.none";
            }
            if (acwr < 0.8) {
                return "calendar.load.low";
            }
            if (acwr <= 1.3) {
                return "calendar.load.ok";
            }
            return "calendar.load.high";
        }
    }

    private TrainingCalendarService() {
    }

    /** 某月每天的统计（按日期升序，只包含有训练的天）。 */
    public static List<DayStat> monthStats(TrainingPlan plan, YearMonth month) {
        Map<LocalDate, DayStat> stats = new LinkedHashMap<>();
        for (TrainingSession session : sessions(plan)) {
            LocalDate date = session.getDate();
            if (YearMonth.from(date).equals(month)) {
                DayStat old = stats.get(date);
                double volume = session.getTotalVolume();
                stats.put(date, new DayStat(date, (old == null ? 0 : old.sessions()) + 1,
                        (old == null ? 0 : old.volume()) + volume));
            }
        }
        return new ArrayList<>(stats.values());
    }

    /** 最近 n 天（含今天）的每日统计，缺失日期 sessions=0。 */
    public static List<DayStat> lastDays(TrainingPlan plan, LocalDate today, int days) {
        Map<LocalDate, DayStat> byDate = new LinkedHashMap<>();
        for (int i = days - 1; i >= 0; i--) {
            LocalDate date = today.minusDays(i);
            byDate.put(date, new DayStat(date, 0, 0));
        }
        for (TrainingSession session : sessions(plan)) {
            DayStat old = byDate.get(session.getDate());
            if (old != null) {
                byDate.put(session.getDate(), new DayStat(session.getDate(),
                        old.sessions() + 1, old.volume() + session.getTotalVolume()));
            }
        }
        return new ArrayList<>(byDate.values());
    }

    /** 7 天急性负荷（训练量总和）。 */
    public static double acuteLoad(TrainingPlan plan, LocalDate today) {
        return lastDays(plan, today, 7).stream().mapToDouble(DayStat::volume).sum();
    }

    /** 28 天慢性负荷（按周平均）。 */
    public static double chronicWeeklyLoad(TrainingPlan plan, LocalDate today) {
        return lastDays(plan, today, 28).stream().mapToDouble(DayStat::volume).sum() / 4.0;
    }

    /** ACWR = 7 天急性负荷 / 28 天周均慢性负荷。 */
    public static LoadSummary loadSummary(TrainingPlan plan, LocalDate today) {
        double acute = acuteLoad(plan, today);
        double chronic = chronicWeeklyLoad(plan, today);
        double acwr = chronic <= 0 ? 0 : acute / chronic;
        return new LoadSummary(acute, chronic, acwr);
    }

    private static List<TrainingSession> sessions(TrainingPlan plan) {
        List<TrainingSession> sessions = new ArrayList<>();
        if (plan == null) {
            return sessions;
        }
        for (TrainingSession session : plan.getSessions()) {
            if (session != null && !session.isEmpty()) {
                sessions.add(session);
            }
        }
        return sessions;
    }
}
