package app;

import agent.AgentPolicy;
import agent.AgentToolContext;
import agent.ToolRegistry;
import agent.ToolResult;
import application.adaptive.GoalState;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import service.FatigueEstimator;
import service.InjuryRiskAnalyzer;
import service.IntensityCalculator;
import service.PlanScoringService;
import service.ProgressAnalyzer;
import service.TrainingReportComposer;
import service.TrainingSuggestionEngine;
import storage.AdaptiveDecisionStorage;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import storage.TrainingSessionStorage;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** RC4 安装后主业务流程冒烟：创建计划/训练/保存/报告/自适应查询；--verify 进程重开验证。 */
public final class Rc4Smoke {

    private static final String PLAN = "RC4 Smoke Plan";
    private static final String GOAL = "rc4-smoke-goal";

    public static void main(String[] args) throws Exception {
        String dataDir = arg(args, "--data-dir", null);
        if (dataDir != null) System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir);
        try {
            Path tmp = (dataDir == null ? StoragePaths.dataDir() : Path.of(dataDir)).resolve("tmp");
            Files.createDirectories(tmp);
            System.setProperty("org.sqlite.tmpdir", tmp.toAbsolutePath().toString());
            System.setProperty("java.io.tmpdir", tmp.toAbsolutePath().toString());
        } catch (Exception ignored) {
        }
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        boolean verify = java.util.Arrays.asList(args).contains("--verify");
        if (verify) verify(); else create();
    }

    private static void create() throws Exception {
        TrainingPlan plan = new TrainingPlan(PLAN);
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        LocalDate date = LocalDate.now();
        String workoutUuid = Database.inTransaction(connection ->
                service.PlannedWorkoutStore.insertScheduled(connection,
                        new service.PlannedWorkoutStore.NewScheduledWorkout(PLAN, date, "RC4 Day",
                                "chest", null, "", List.of(new service.PlannedWorkoutStore.PlannedExercise(
                                "卧推", 3, 8, 8, 60)), "PLANNED")),
                "创建训练日程失败");
        service.PlannedWorkoutStore.ScheduledWorkout scheduled = service.PlannedWorkoutStore
                .loadScheduled(PLAN).stream().filter(item -> workoutUuid.equals(item.uuid()))
                .findFirst().orElseThrow();
        service.PlannedWorkoutStore.PlannedWorkout legacy =
                new service.PlannedWorkoutStore.PlannedWorkout(date, "RC4 Day", "chest",
                        scheduled.exercises());
        application.workout.WorkoutSessionModel model =
                application.workout.WorkoutSessionModel.fromScheduled(plan, scheduled, date);
        for (application.workout.WorkoutSessionModel.SetEntry entry
                : model.entriesFor("卧推")) {
            model.completeSet(entry.id(), 60.0,
                    entry.targetReps() == null ? 8 : entry.targetReps(), null, null);
        }
        TrainingSession session = model.toTrainingSession(8.0);
        assertTrue(workoutUuid.equals(session.getSourceWorkoutUuid()),
                "生产模型必须持久化来源 workoutUuid");
        assertTrue(date.equals(session.getSourcePlannedDate()),
                "生产模型必须持久化来源计划日期");
        new application.TrainingApplicationService().finishSession(plan, session, null);
        new TrainingSessionStorage().loadAllSessions(plan);
        GoalState goal = new GoalState(GOAL, Database.DEFAULT_PROFILE_ID, "STRENGTH",
                "strength_e1rm_kg", "UP", "卧推", 100.0, 8, "{}", 1, "HIGH",
                "ACTIVE", 1, Instant.now().toString(), null, "kg", null, null, 1.0,
                GoalState.ACHIEVEMENT_IN_PROGRESS, null);
        new AdaptiveDecisionStorage().saveGoal(goal);
        String report = report(plan);
        Path reportFile = Path.of(StoragePaths.dataDir().toString(), "rc4-smoke-report.txt");
        Files.writeString(reportFile, report, java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(report != null && report.length() > 100, "报告应有实际内容");
        String adaptive = adaptiveQuery();
        assertTrue(adaptive.contains("卧推"), "自适应查询应返回目标");
        System.out.println("RC4_SMOKE create OK plan=" + PLAN + " reportBytes="
                + report.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
    }

    private static void verify() throws Exception {
        TrainingPlan plan = new DatabaseTrainingPlanStorage().loadPlanDefinition(PLAN);
        assertTrue(plan != null, "重开后计划应存在");
        new TrainingSessionStorage().loadAllSessions(plan);
        // 身份规则：同日可能有多条会话，验证必须按当天全部会话定位，不能只取第一条。
        assertFalse(plan.getSessionsByDate(LocalDate.now()).isEmpty(),
                "重开后训练会话应存在");
        TrainingSession restored = plan.getSessionsByDate(LocalDate.now()).stream()
                .filter(item -> item.getSourceWorkoutUuid() != null
                        && !item.getSourceWorkoutUuid().isBlank())
                .findFirst().orElse(null);
        assertTrue(restored != null, "重开后来源 workoutUuid 应保留");
        assertTrue(LocalDate.now().equals(restored.getSourcePlannedDate()),
                "重开后来源计划日期应保留");
        assertTrue(Database.getSchemaVersion() == Database.SCHEMA_VERSION,
                "重开后 schema 应为当前版本");
        String adaptive = adaptiveQuery();
        assertTrue(adaptive.contains("卧推"), "重开后自适应查询应返回目标");
        Path reportFile = Path.of(StoragePaths.dataDir().toString(), "rc4-smoke-report.txt");
        assertTrue(Files.isRegularFile(reportFile), "重开后报告应存在");
        System.out.println("RC4_SMOKE verify OK schema=" + Database.getSchemaVersion()
                + " reportBytes=" + Files.size(reportFile));
    }

    private static String adaptiveQuery() {
        ToolRegistry registry = new ToolRegistry();
        ToolResult result = registry.invoke("rc4-smoke", AgentToolContext.defaults(),
                AgentPolicy.TOOL_ADAPTIVE_STATUS, "{}");
        assertTrue(result.ok(), "自适应查询失败：" + result.payloadJson());
        return result.payloadJson();
    }

    private static String report(TrainingPlan plan) {
        VolumeCalculatorAlias volume = new VolumeCalculatorAlias();
        IntensityCalculator intensity = new IntensityCalculator();
        FatigueEstimator fatigue = new FatigueEstimator();
        InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume.calc(), intensity, fatigue);
        PlanScoringService scoring = new PlanScoringService(volume.calc(), intensity, fatigue, risk);
        ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
        TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(volume.calc(), intensity, fatigue, progress);
        return TrainingReportComposer.compose(plan, LocalDate.now().minusDays(7), LocalDate.now(),
                new TrainingReportComposer.Sections(true, true, true, true, true, true, true),
                scoring, fatigue, progress, suggestion, risk);
    }

    private static String arg(String[] args, String key, String fallback) {
        for (int i = 0; i + 1 < args.length; i++) {
            if (key.equals(args[i])) return args[i + 1];
        }
        return fallback;
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }

    private static void assertFalse(boolean condition, String message) {
        if (condition) throw new IllegalStateException(message);
    }

    /** 只用于保留既有构造依赖，避免与 service.VolumeCalculator 命名冲突。 */
    private record VolumeCalculatorAlias() {
        service.VolumeCalculator calc() {
            return new service.VolumeCalculator();
        }
    }
}
