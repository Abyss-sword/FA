package application.analysis.core;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 3.3 硬化 A：缺失 uuid/client_id 时回退 ID 的确定性。
 *
 * <p>同一份数据只要内容相同，会话/记录/组按任意顺序遍历都必须得到同一组稳定 ID；
 * 重复内容用确定性序号区分，不能互相覆盖。</p>
 */
class AnalysisDatasetStableIdsTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 1);

    private static TrainingPlan plan(boolean reversed) {
        TrainingPlan plan = new TrainingPlan("稳定ID计划");
        plan.setUuid("stable-plan");
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        plan.addExercise(squat);
        List<TrainingSet> benchSets = new ArrayList<>(List.of(new TrainingSet(60, 8),
                new TrainingSet(62.5, 6)));
        List<TrainingSet> squatSets = new ArrayList<>(List.of(new TrainingSet(100, 5)));
        List<TrainingRecord> records = new ArrayList<>(List.of(
                new TrainingRecord(bench, benchSets, 8.0, 0.4),
                new TrainingRecord(squat, squatSets, 8.0, 0.0)));
        List<TrainingSession> sessions = new ArrayList<>(List.of(
                new TrainingSession(DAY, "第一次"),
                new TrainingSession(DAY.minusDays(3), "第二次")));
        for (TrainingSession session : sessions) {
            for (TrainingRecord record : records) {
                session.addRecord(new TrainingRecord(record.getExercise(),
                        copy(record.getSets()), record.getRpe(), record.getVelocity()));
            }
        }
        if (reversed) {
            java.util.Collections.reverse(sessions);
        }
        for (TrainingSession session : sessions) {
            TrainingSession target = new TrainingSession(session.getDate(), session.getTitle());
            List<TrainingRecord> sessionRecords = session.getRecords();
            if (reversed) {
                java.util.Collections.reverse(sessionRecords);
            }
            for (TrainingRecord record : sessionRecords) {
                List<TrainingSet> sets = record.getSets();
                if (reversed) {
                    java.util.Collections.reverse(sets);
                }
                target.addRecord(new TrainingRecord(record.getExercise(), sets,
                        record.getRpe(), record.getVelocity()));
            }
            plan.addSession(target);
        }
        return plan;
    }

    private static List<TrainingSet> copy(List<TrainingSet> sets) {
        List<TrainingSet> values = new ArrayList<>();
        for (TrainingSet set : sets) {
            TrainingSet copy = new TrainingSet(set.getWeight(), set.getReps());
            copy.setState(set.getState());
            copy.setWarmup(set.isWarmup());
            copy.setRpe(set.getRpe());
            values.add(copy);
        }
        return values;
    }

    private static String setKey(AnalysisDataset.SetInfo set) {
        return set.sessionId() + "|" + set.exerciseName() + "|" + set.weightKg() + "|" + set.reps();
    }

    @Test
    @DisplayName("会话/记录/组遍历顺序变化不改变稳定 ID")
    void idsAreIndependentOfTraversalOrder() {
        AnalysisDataset forward = AnalysisDatasetBuilder.from(plan(false), Instant.EPOCH);
        AnalysisDataset reversed = AnalysisDatasetBuilder.from(plan(true), Instant.EPOCH);
        assertEquals(6, forward.sets().size(), "2 个会话 × (卧推 2 组 + 深蹲 1 组)");
        assertEquals(6, reversed.sets().size());

        assertEquals(forward.sessions().stream().map(AnalysisDataset.SessionInfo::id)
                        .collect(Collectors.toSet()),
                reversed.sessions().stream().map(AnalysisDataset.SessionInfo::id)
                        .collect(Collectors.toSet()));

        Map<String, String> forwardSetIds = forward.sets().stream()
                .collect(Collectors.toMap(AnalysisDatasetStableIdsTest::setKey,
                        AnalysisDataset.SetInfo::id, (left, right) -> left, LinkedHashMap::new));
        Map<String, String> reversedSetIds = reversed.sets().stream()
                .collect(Collectors.toMap(AnalysisDatasetStableIdsTest::setKey,
                        AnalysisDataset.SetInfo::id, (left, right) -> left, LinkedHashMap::new));
        assertEquals(forwardSetIds, reversedSetIds, "相同组内容必须得到相同回退 ID");

        assertEquals(forward.records().stream().map(AnalysisDataset.RecordInfo::id)
                        .collect(Collectors.toSet()),
                reversed.records().stream().map(AnalysisDataset.RecordInfo::id)
                        .collect(Collectors.toSet()));
    }

    @Test
    @DisplayName("相同内容重复组得到不同 ID，且重复构建完全确定")
    void duplicateContentStillUniqueAndDeterministic() {
        TrainingPlan plan = new TrainingPlan("重复组计划");
        plan.setUuid("dup-plan");
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        TrainingSession session = new TrainingSession(DAY, "重复组");
        TrainingRecord record = new TrainingRecord(bench,
                new ArrayList<>(List.of(new TrainingSet(60, 8), new TrainingSet(60, 8))), 8.0, 0);
        session.addRecord(record);
        plan.addSession(session);

        AnalysisDataset first = AnalysisDatasetBuilder.from(plan, Instant.EPOCH);
        AnalysisDataset second = AnalysisDatasetBuilder.from(plan, Instant.EPOCH);
        List<String> firstIds = ids(first);
        List<String> secondIds = ids(second);
        assertEquals(firstIds, secondIds, "重复构建必须得到相同回退 ID");
        Set<String> unique = Set.copyOf(firstIds);
        assertEquals(2, unique.size(), "重复内容组也必须各有唯一 ID");
        assertFalse(first.sessions().get(0).id().isBlank(), "会话回退 ID 必须非空");
    }

    private static List<String> ids(AnalysisDataset dataset) {
        return dataset.sets().stream().map(AnalysisDataset.SetInfo::id).sorted().toList();
    }
}
