package intelligence.nutrition;

import intelligence.E1rmCalculator;
import model.BodyMeasurement;
import model.DietEntry;
import model.Exercise;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 从现有模型数据构造个人基线样本（只读转换，不写库）。
 *
 * <p>所有转换都遵守“缺失不当 0”：没有体重/次数的记录不会生成 0 值样本；
 * 旧数据缺少完整度元数据时饮食完整度按不完整计（保守）。</p>
 */
public final class BaselineSampleFactory {

    private BaselineSampleFactory() {
    }

    /** 体重样本（只取有效体重，来源 body:日期）。 */
    public static List<PersonalBaselineSample> weightSamples(List<BodyMeasurement> measurements) {
        List<PersonalBaselineSample> samples = new ArrayList<>();
        if (measurements == null) {
            return samples;
        }
        for (BodyMeasurement measurement : measurements) {
            if (measurement != null && measurement.getDate() != null && measurement.getWeight() != null
                    && Double.isFinite(measurement.getWeight()) && measurement.getWeight() > 0) {
                samples.add(new PersonalBaselineSample(measurement.getDate(), measurement.getWeight(),
                        "body:" + measurement.getDate()));
            }
        }
        samples.sort(Comparator.comparing(PersonalBaselineSample::date));
        return samples;
    }

    /** 每日训练量样本（kg；只计已完成工作组，来源 session:uuid/日期）。 */
    public static List<PersonalBaselineSample> dailyVolumeSamples(List<TrainingSession> sessions) {
        return sessionAggregates(sessions, Aggregate.VOLUME);
    }

    /** 每日工作组数样本（只计已完成非热身组）。 */
    public static List<PersonalBaselineSample> dailyWorkingSetSamples(List<TrainingSession> sessions) {
        return sessionAggregates(sessions, Aggregate.WORKING_SETS);
    }

    /** 某动作每次训练的 e1RM 样本（按 Epley 口径，不可估计的记录跳过）。 */
    public static List<PersonalBaselineSample> e1rmSamples(List<TrainingSession> sessions, String exerciseName) {
        List<PersonalBaselineSample> samples = new ArrayList<>();
        if (sessions == null || exerciseName == null || exerciseName.isBlank()) {
            return samples;
        }
        String target = exerciseName.trim();
        for (TrainingSession session : sortedCompleted(sessions)) {
            Double best = null;
            for (TrainingRecord record : session.getRecords()) {
                if (record == null || !matches(record, target)) {
                    continue;
                }
                for (TrainingSet set : record.getSets()) {
                    if (!isCompletedWorkingSet(set)) {
                        continue;
                    }
                    Double e1rm = E1rmCalculator.estimate(set.getWeight(), set.getReps(), true, false,
                            set.getRir(), set.getRpe(), set.isFailed(), null);
                    if (e1rm != null && (best == null || e1rm > best)) {
                        best = e1rm;
                    }
                }
            }
            if (best != null) {
                samples.add(new PersonalBaselineSample(session.getDate(), best, sessionRef(session)));
            }
        }
        return samples;
    }

    /** 每日饮食完整度样本（0–1：完整条目数 / 条目数；旧数据缺少完整度按不完整计）。 */
    public static List<PersonalBaselineSample> dailyDietCompletenessSamples(List<DietEntry> entries) {
        List<PersonalBaselineSample> samples = new ArrayList<>();
        if (entries == null) {
            return samples;
        }
        TreeMap<LocalDate, List<DietEntry>> byDate = new TreeMap<>();
        for (DietEntry entry : entries) {
            if (entry != null && entry.date() != null) {
                byDate.computeIfAbsent(entry.date(), key -> new ArrayList<>()).add(entry);
            }
        }
        for (Map.Entry<LocalDate, List<DietEntry>> day : byDate.entrySet()) {
            int complete = 0;
            for (DietEntry entry : day.getValue()) {
                if (DietEntry.COMPLETE.equals(entry.completeness())) {
                    complete++;
                }
            }
            double ratio = day.getValue().isEmpty() ? 0.0 : complete / (double) day.getValue().size();
            samples.add(new PersonalBaselineSample(day.getKey(), ratio, "diet:" + day.getKey()));
        }
        return samples;
    }

    private enum Aggregate {
        VOLUME,
        WORKING_SETS
    }

    private static List<PersonalBaselineSample> sessionAggregates(List<TrainingSession> sessions, Aggregate aggregate) {
        List<PersonalBaselineSample> samples = new ArrayList<>();
        for (TrainingSession session : sortedCompleted(sessions)) {
            double volume = 0.0;
            int sets = 0;
            for (TrainingRecord record : session.getRecords()) {
                if (record == null) {
                    continue;
                }
                for (TrainingSet set : record.getSets()) {
                    if (!isCompletedWorkingSet(set)) {
                        continue;
                    }
                    sets++;
                    volume += set.getWeight() * set.getReps();
                }
            }
            if (sets == 0) {
                continue;
            }
            double value = aggregate == Aggregate.VOLUME ? volume : sets;
            samples.add(new PersonalBaselineSample(session.getDate(), value, sessionRef(session)));
        }
        return samples;
    }

    private static List<TrainingSession> sortedCompleted(List<TrainingSession> sessions) {
        List<TrainingSession> result = new ArrayList<>();
        if (sessions == null) {
            return result;
        }
        for (TrainingSession session : sessions) {
            if (session != null && TrainingSession.STATUS_COMPLETED.equals(session.getStatus())) {
                result.add(session);
            }
        }
        result.sort(Comparator.comparing(TrainingSession::getDate));
        return result;
    }

    private static boolean matches(TrainingRecord record, String exerciseName) {
        Exercise exercise = record.getExercise();
        return exercise != null && exercise.getName() != null && exerciseName.equals(exercise.getName().trim());
    }

    private static boolean isCompletedWorkingSet(TrainingSet set) {
        return set != null && TrainingSet.STATE_COMPLETED.equals(set.getState()) && !set.isWarmup();
    }

    private static String sessionRef(TrainingSession session) {
        String uuid = session.getUuid();
        return "session:" + (uuid == null || uuid.isBlank() ? session.getDate().toString() : uuid);
    }
}
