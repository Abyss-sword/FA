package service;

import model.Exercise;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 个人纪录（PR）识别。
 *
 * <p>规则：负重动作以「历史最大重量」判定 PR，自重动作以「历史最大次数」判定。
 * 同一会话内多次刷新纪录也会全部计入（更符合用户直觉）。
 */
public final class PersonalRecordService {

    private PersonalRecordService() {
    }

    private static List<TrainingSession> sortedSessions(TrainingPlan plan) {
        List<TrainingSession> sessions = new ArrayList<>();
        if (plan == null) {
            return sessions;
        }
        for (TrainingSession session : plan.getSessions()) {
            if (session != null && !session.isEmpty()) {
                sessions.add(session);
            }
        }
        sessions.sort(Comparator.comparing(TrainingSession::getDate));
        return sessions;
    }

    /** 每个会话里产生的 PR 次数（按会话对象身份作 key）。 */
    public static Map<TrainingSession, Integer> countBySession(TrainingPlan plan) {
        Map<TrainingSession, Integer> counts = new IdentityHashMap<>();
        Map<String, Double> bestWeight = new HashMap<>();
        Map<String, Integer> bestReps = new HashMap<>();
        for (TrainingSession session : sortedSessions(plan)) {
            int count = 0;
            for (TrainingRecord record : session.getRecords()) {
                String name = record.getExercise().getName();
                boolean weighted = record.getExercise().isWeighted();
                for (TrainingSet set : record.getSets()) {
                    if (weighted) {
                        double weight = set.getWeight();
                        if (weight > bestWeight.getOrDefault(name, 0.0) + 1e-9) {
                            bestWeight.put(name, weight);
                            count++;
                        }
                    } else {
                        int reps = set.getReps();
                        if (reps > bestReps.getOrDefault(name, 0)) {
                            bestReps.put(name, reps);
                            count++;
                        }
                    }
                }
            }
            counts.put(session, count);
        }
        return counts;
    }

    /**
     * 返回所有 PR 的集合，key 形如 {@code 日期|动作名|重量|次数}，
     * 便于在训练详情里标出哪一组是 PR。
     */
    public static Set<String> prKeys(TrainingPlan plan) {
        Set<String> keys = new HashSet<>();
        Map<String, Double> bestWeight = new HashMap<>();
        Map<String, Integer> bestReps = new HashMap<>();
        for (TrainingSession session : sortedSessions(plan)) {
            LocalDate date = session.getDate();
            for (TrainingRecord record : session.getRecords()) {
                Exercise exercise = record.getExercise();
                String name = exercise.getName();
                boolean weighted = exercise.isWeighted();
                for (TrainingSet set : record.getSets()) {
                    if (weighted) {
                        double weight = set.getWeight();
                        if (weight > bestWeight.getOrDefault(name, 0.0) + 1e-9) {
                            bestWeight.put(name, weight);
                            keys.add(key(date, name, weight, set.getReps()));
                        }
                    } else {
                        int reps = set.getReps();
                        if (reps > bestReps.getOrDefault(name, 0)) {
                            bestReps.put(name, reps);
                            keys.add(key(date, name, set.getWeight(), reps));
                        }
                    }
                }
            }
        }
        return keys;
    }

    /**
     * 计算“即将新增”的记录会产生多少个新 PR（用于保存前的提示）。
     * 以 {@code date} 之前的历史为基准，同一批记录内多次刷新纪录也会计数。
     */
    public static int countNewPrs(TrainingPlan plan, LocalDate date, List<TrainingRecord> records) {
        Map<String, Double> bestWeight = new HashMap<>();
        Map<String, Integer> bestReps = new HashMap<>();
        for (TrainingSession session : sortedSessions(plan)) {
            if (!session.getDate().isBefore(date)) {
                continue;
            }
            for (TrainingRecord record : session.getRecords()) {
                accumulate(record, bestWeight, bestReps);
            }
        }
        int count = 0;
        if (records != null) {
            for (TrainingRecord record : records) {
                String name = record.getExercise().getName();
                boolean weighted = record.getExercise().isWeighted();
                for (TrainingSet set : record.getSets()) {
                    if (weighted) {
                        double weight = set.getWeight();
                        if (weight > bestWeight.getOrDefault(name, 0.0) + 1e-9) {
                            bestWeight.put(name, weight);
                            count++;
                        }
                    } else {
                        int reps = set.getReps();
                        if (reps > bestReps.getOrDefault(name, 0)) {
                            bestReps.put(name, reps);
                            count++;
                        }
                    }
                }
            }
        }
        return count;
    }

    private static void accumulate(TrainingRecord record,
                                   Map<String, Double> bestWeight,
                                   Map<String, Integer> bestReps) {
        String name = record.getExercise().getName();
        if (record.getExercise().isWeighted()) {
            for (TrainingSet set : record.getSets()) {
                if (set.getWeight() > bestWeight.getOrDefault(name, 0.0) + 1e-9) {
                    bestWeight.put(name, (double) set.getWeight());
                }
            }
        } else {
            for (TrainingSet set : record.getSets()) {
                if (set.getReps() > bestReps.getOrDefault(name, 0)) {
                    bestReps.put(name, set.getReps());
                }
            }
        }
    }

    /** 判断某一组是否为 PR。 */
    public static boolean isPr(Set<String> prKeys, TrainingSession session, TrainingRecord record, TrainingSet set) {
        return session != null && record != null && set != null
                && prKeys.contains(key(session.getDate(), record.getExercise().getName(),
                set.getWeight(), set.getReps()));
    }

    private static String key(LocalDate date, String exerciseName, double weight, int reps) {
        return date + "|" + exerciseName + "|" + weight + "|" + reps;
    }
}
