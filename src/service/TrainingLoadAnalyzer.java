package service;

import model.TrainingPlan;
import model.TrainingSession;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 训练负荷曲线：逐日计算 7 天急性负荷、28 天周均慢性负荷与 ACWR，
 * 用于「负荷-恢复」可视化。
 */
public final class TrainingLoadAnalyzer {

    public record LoadPoint(LocalDate date, double acute, double chronic, double acwr) {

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

    private TrainingLoadAnalyzer() {
    }

    /** 最近 days 天的负荷序列（按日期升序）。 */
    public static List<LoadPoint> series(TrainingPlan plan, LocalDate end, int days) {
        Map<LocalDate, Double> daily = dailyVolumes(plan);
        List<LoadPoint> points = new ArrayList<>();
        for (int i = days - 1; i >= 0; i--) {
            LocalDate date = end.minusDays(i);
            double acute = window(daily, date, 7);
            double chronic = window(daily, date, 28) / 4.0;
            double acwr = chronic <= 0 ? 0 : acute / chronic;
            points.add(new LoadPoint(date, acute, chronic, acwr));
        }
        return points;
    }

    public static Map<LocalDate, Double> dailyVolumes(TrainingPlan plan) {
        Map<LocalDate, Double> daily = new HashMap<>();
        if (plan == null) {
            return daily;
        }
        for (TrainingSession session : plan.getSessions()) {
            if (session == null || session.isEmpty()) {
                continue;
            }
            daily.merge(session.getDate(), session.getTotalVolume(), Double::sum);
        }
        return daily;
    }

    private static double window(Map<LocalDate, Double> daily, LocalDate end, int days) {
        double sum = 0;
        for (int i = 0; i < days; i++) {
            sum += daily.getOrDefault(end.minusDays(i), 0.0);
        }
        return sum;
    }
}
