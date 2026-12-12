package service;

import model.BodyMeasurement;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 趋势分析：e1RM 长期趋势、体成分趋势，以及基于 RPE 的 RIR 估计。
 *
 * <p>e1RM 采用 Epley 公式，按每次训练中每个动作的最佳组计算；
 * RIR 由最近记录的 RPE 粗略估计（RIR ≈ 10 - RPE）。
 */
public final class TrendAnalyzer {

    public record E1rmPoint(LocalDate date, double value) {
    }

    public record BodyPoint(LocalDate date, Double weight, Double bodyFat) {
    }

    private TrendAnalyzer() {
    }

    public static double estimate1RM(double weight, int reps) {
        return reps <= 0 ? weight : weight * (1 + reps / 30.0);
    }

    /** 每个动作的 e1RM 趋势（按日期升序）。 */
    public static Map<String, List<E1rmPoint>> e1rmTrends(TrainingPlan plan) {
        Map<String, List<E1rmPoint>> trends = new LinkedHashMap<>();
        if (plan == null) {
            return trends;
        }
        List<TrainingSession> sessions = new ArrayList<>(plan.getSessions());
        sessions.removeIf(session -> session == null || session.isEmpty());
        sessions.sort(Comparator.comparing(TrainingSession::getDate));
        for (TrainingSession session : sessions) {
            Map<String, Double> bestPerExercise = new LinkedHashMap<>();
            for (TrainingRecord record : session.getRecords()) {
                String name = record.getExercise().getName();
                for (TrainingSet set : record.getSets()) {
                    double e1rm = estimate1RM(set.getWeight(), set.getReps());
                    bestPerExercise.merge(name, e1rm, Math::max);
                }
            }
            for (Map.Entry<String, Double> entry : bestPerExercise.entrySet()) {
                trends.computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
                        .add(new E1rmPoint(session.getDate(), entry.getValue()));
            }
        }
        return trends;
    }

    /** 身体数据趋势（按日期升序）。 */
    public static List<BodyPoint> bodyTrend(TrainingPlan plan) {
        List<BodyPoint> points = new ArrayList<>();
        if (plan == null || plan.getBodyDataManager() == null) {
            return points;
        }
        List<BodyMeasurement> measurements = new ArrayList<>(plan.getBodyDataManager().getAllMeasurements());
        measurements.removeIf(m -> m == null);
        measurements.sort(Comparator.comparing(BodyMeasurement::getDate));
        for (BodyMeasurement measurement : measurements) {
            points.add(new BodyPoint(measurement.getDate(), measurement.getWeight(),
                    measurement.getBodyFatPercentage()));
        }
        return points;
    }

    /** 生成趋势 Markdown（用于富文本展示）。 */
    public static String toMarkdown(TrainingPlan plan) {
        LanguageManager lang = LanguageManager.getInstance();
        StringBuilder sb = new StringBuilder();
        sb.append("## ").append(lang.getString("trend.section.e1rm")).append("\n");

        Map<String, List<E1rmPoint>> trends = e1rmTrends(plan);
        if (trends.isEmpty()) {
            sb.append("- ").append(lang.getString("trend.e1rm.no.data")).append("\n");
        } else {
            for (Map.Entry<String, List<E1rmPoint>> entry : trends.entrySet()) {
                List<E1rmPoint> points = entry.getValue();
                E1rmPoint first = points.get(0);
                E1rmPoint last = points.get(points.size() - 1);
                double change = first.value() == 0 ? 0 : (last.value() - first.value()) / first.value() * 100;
                sb.append("- ").append(java.text.MessageFormat.format(
                        lang.getString("trend.e1rm.line"), entry.getKey(),
                        format(first.value()), format(last.value()), String.format("%+.1f%%", change)))
                        .append("\n");
            }
        }

        sb.append("\n## ").append(lang.getString("trend.section.body")).append("\n");
        List<BodyPoint> body = bodyTrend(plan);
        if (body.isEmpty()) {
            sb.append("- ").append(lang.getString("trend.body.no.data")).append("\n");
        } else {
            BodyPoint firstWeight = firstWithWeight(body);
            BodyPoint lastWeight = lastWithWeight(body);
            if (firstWeight != null && lastWeight != null) {
                sb.append("- ").append(java.text.MessageFormat.format(
                        lang.getString("trend.body.weight"),
                        format(firstWeight.weight()), format(lastWeight.weight()),
                        String.format("%+.1f", lastWeight.weight() - firstWeight.weight())))
                        .append("\n");
            }
            BodyPoint firstFat = firstWithFat(body);
            BodyPoint lastFat = lastWithFat(body);
            if (firstFat != null && lastFat != null) {
                sb.append("- ").append(java.text.MessageFormat.format(
                        lang.getString("trend.body.fat"),
                        format(firstFat.bodyFat()), format(lastFat.bodyFat()),
                        String.format("%+.1f", lastFat.bodyFat() - firstFat.bodyFat())))
                        .append("\n");
            }
        }
        return sb.toString();
    }

    private static BodyPoint firstWithWeight(List<BodyPoint> points) {
        for (BodyPoint point : points) {
            if (point.weight() != null) {
                return point;
            }
        }
        return null;
    }

    private static BodyPoint lastWithWeight(List<BodyPoint> points) {
        for (int i = points.size() - 1; i >= 0; i--) {
            if (points.get(i).weight() != null) {
                return points.get(i);
            }
        }
        return null;
    }

    private static BodyPoint firstWithFat(List<BodyPoint> points) {
        for (BodyPoint point : points) {
            if (point.bodyFat() != null) {
                return point;
            }
        }
        return null;
    }

    private static BodyPoint lastWithFat(List<BodyPoint> points) {
        for (int i = points.size() - 1; i >= 0; i--) {
            if (points.get(i).bodyFat() != null) {
                return points.get(i);
            }
        }
        return null;
    }

    private static String format(double value) {
        return String.format("%.1f", value);
    }
}
