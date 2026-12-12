package intelligence;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.LocalDate;
import java.util.List;

/** 测试夹具：构造模型对象，避免每个测试重复样板代码。 */
final class TestFixtures {

    private TestFixtures() {
    }

    static Exercise weighted(String name, MuscleGroup group) {
        return new Exercise(name, group, ExerciseType.WEIGHTED);
    }

    static Exercise bodyweight(String name, MuscleGroup group) {
        return new Exercise(name, group, ExerciseType.BODYWEIGHT);
    }

    static TrainingSet set(double weight, int reps) {
        return new TrainingSet(weight, reps);
    }

    static TrainingSet set(double weight, int reps, double rir) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setRir(rir);
        return set;
    }

    static TrainingSet warmupSet(double weight, int reps) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setWarmup(true);
        return set;
    }

    static TrainingSet failedSet(double weight, int reps) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setFailed(true);
        return set;
    }

    static TrainingSet skippedSet(double weight, int reps) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setState(TrainingSet.STATE_SKIPPED);
        return set;
    }

    static TrainingRecord record(Exercise exercise, TrainingSet... sets) {
        return new TrainingRecord(exercise, List.of(sets), 0.0, 0.0);
    }

    static TrainingRecord recordWithRpe(Exercise exercise, double rpe, TrainingSet... sets) {
        return new TrainingRecord(exercise, List.of(sets), rpe, 0.0);
    }

    static TrainingSession session(TrainingPlan plan, LocalDate date, TrainingRecord... records) {
        TrainingSession session = new TrainingSession(date);
        for (TrainingRecord record : records) {
            session.addRecord(record);
        }
        plan.addSession(session);
        return session;
    }

    static TrainingSession sessionWithTimes(TrainingSession session, String startedAt, String endedAt) {
        session.setLocalStartedAt(startedAt);
        session.setEndedAt(endedAt);
        return session;
    }

    /** 构造进阶引擎用的可比会话。 */
    static ComparableSession comparable(LocalDate date, String exerciseName, String equipment,
                                        String sourceId, SetOutcome... sets) {
        return ComparableSession.of(date, exerciseName, TrackingType.WEIGHT_REPS, equipment, sourceId, sets);
    }

    static SetOutcome work(double weight, int reps, Double rir) {
        return SetOutcome.completed(weight, reps, rir, null);
    }

    static SetOutcome work(double weight, int reps) {
        return SetOutcome.completed(weight, reps);
    }

    /** 固定动作元数据端口：只认识明确给出元数据的动作名，其余返回空（走兜底并标记未知器械）。 */
    static ExerciseMetaPort metaPort(String exerciseName, ExerciseMeta meta) {
        return name -> exerciseName.equals(name) ? java.util.Optional.of(meta) : java.util.Optional.empty();
    }
}
