import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
import service.SmartCoachService;
import service.TrendAnalyzer;
import service.VolumeCalculator;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import storage.TrainingSessionStorage;

/**
 * FitnessAnalyzer 3.0 M1 基准探针（scripts/bench 专用，不属于生产源码）。
 *
 * 只通过应用现有 storage/service API 工作，不修改数据库结构：
 *   seed  在隔离数据目录生成固定合成库（默认 500 session / 4500 组）供热启动使用；
 *   write 采样 TrainingSessionStorage.saveSession（1 动作 30 组）；
 *   stats 采样 TrendAnalyzer/SmartCoachService 核心统计（500 session / 4500 组）。
 *
 * 数据目录一律由 -Dfitnessanalyzer.dataDir=<target/bench/...> 指定；探针不读取、不写入真实用户数据目录。
 * 输出为单行 ASCII JSON（非 ASCII 字符转义为 \\uXXXX），便于 PowerShell 解析，不受控制台编码影响。
 */
public final class BenchProbe {

    private BenchProbe() {
    }

    public static void main(String[] args) {
        if (args.length == 0) {
            usage();
            System.exit(2);
        }
        String dataDir = System.getProperty("fitnessanalyzer.dataDir", "");
        if (dataDir.isBlank() || !new java.io.File(dataDir).isAbsolute()) {
            System.err.println("FATAL: -Dfitnessanalyzer.dataDir 必须指向绝对路径的隔离目录");
            System.exit(2);
        }
        try {
            switch (args[0]) {
                case "seed" -> seed(args);
                case "write" -> write(args);
                case "stats" -> stats(args);
                default -> {
                    System.err.println("FATAL: 未知模式 " + args[0]);
                    usage();
                    System.exit(2);
                }
            }
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void usage() {
        System.err.println("用法: BenchProbe <seed|write|stats> [参数...]");
        System.err.println("  seed  [sessionCount=500] [setsPerSession=9]");
        System.err.println("  write [samples=30] [warmup=3] [setsPerSession=30]");
        System.err.println("  stats [samples=30] [warmup=3] [sessionCount=500] [setsPerSession=9]");
    }

    // ---------------------------------------------------------------- seed

    /** 生成固定合成库：每个 session 3 个动作 / 每动作 3 组（默认 500 session / 4500 组）。 */
    private static void seed(String[] args) throws Exception {
        int sessionCount = intArg(args, 1, 500);
        int setsPerSession = intArg(args, 2, 9);
        if (sessionCount < 1 || setsPerSession < 3 || setsPerSession % 3 != 0) {
            throw new IllegalArgumentException("seed 参数需 sessionCount>=1 且 setsPerSession 能被 3 整除");
        }
        int setsPerExercise = setsPerSession / 3;

        // 复用应用默认计划名与动作名，保证热启动时 MainView 能按计划名加载这些会话。
        TrainingPlan demo = new MemoryTrainingPlanStorage().getDemoPlan();
        List<Exercise> exercises = demo.getExercises();
        if (exercises.size() < 3) {
            throw new IllegalStateException("默认计划动作不足 3 个");
        }
        TrainingPlan plan = new TrainingPlan(demo.getName());
        for (int e = 0; e < 3; e++) {
            plan.addExercise(exercises.get(e));
        }

        TrainingSessionStorage storage = new TrainingSessionStorage();
        LocalDate base = LocalDate.of(2024, 1, 1);
        long t0 = System.nanoTime();
        for (int s = 0; s < sessionCount; s++) {
            LocalDate date = base.plusDays(s);
            TrainingSession session = new TrainingSession(date, "bench-seed-" + s);
            for (int e = 0; e < 3; e++) {
                List<TrainingSet> sets = new ArrayList<>();
                for (int k = 0; k < setsPerExercise; k++) {
                    double weight = 40 + (s % 20) + e * 10 + k * 2.5;
                    int reps = 5 + (k % 4);
                    TrainingSet set = new TrainingSet(weight, reps);
                    set.setRpe(8.0);
                    set.setRir(2.0);
                    set.setRestSeconds(90);
                    if (k == setsPerExercise - 1 && s % 5 == 0) {
                        set.setFailed(true);
                    }
                    sets.add(set);
                }
                session.addRecord(new TrainingRecord(exercises.get(e), sets, 8.0, 0.0));
            }
            int id = storage.saveSession(plan, session);
            if (id <= 0) {
                throw new IllegalStateException("seed: saveSession 失败，session " + s);
            }
        }
        long seedMs = (System.nanoTime() - t0) / 1_000_000L;

        Counts counts = counts();
        long expectedSessions = sessionCount;
        long expectedRecords = (long) sessionCount * 3;
        long expectedSets = (long) sessionCount * setsPerSession;
        boolean verified = counts.sessions == expectedSessions
                && counts.records == expectedRecords
                && counts.sets == expectedSets;
        long dbBytes = dbSize();

        Map<String, Object> json = new LinkedHashMap<>();
        json.put("mode", "seed");
        json.put("planName", plan.getName());
        json.put("sessionCount", sessionCount);
        json.put("recordsPerSession", 3);
        json.put("setsPerSession", setsPerSession);
        json.put("expectedSessions", expectedSessions);
        json.put("expectedRecords", expectedRecords);
        json.put("expectedSets", expectedSets);
        json.put("actualSessions", counts.sessions);
        json.put("actualRecords", counts.records);
        json.put("actualSets", counts.sets);
        json.put("verified", verified);
        json.put("seedMs", seedMs);
        json.put("schemaVersion", Database.getSchemaVersion());
        json.put("dbBytes", dbBytes);
        printJson(json);
        if (!verified) {
            throw new IllegalStateException("seed: 数据量与预期不一致");
        }
    }

    // ---------------------------------------------------------------- write

    /** 采样 saveSession（每 session 1 动作 × 30 组，单事务写入）。 */
    private static void write(String[] args) throws Exception {
        int samples = intArg(args, 1, 30);
        int warmup = intArg(args, 2, 3);
        int setsPerSession = intArg(args, 3, 30);
        if (samples < 1 || warmup < 0 || setsPerSession < 1) {
            throw new IllegalArgumentException("write 参数非法");
        }

        TrainingPlan plan = new TrainingPlan("M1-Bench-Write");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        TrainingSessionStorage storage = new TrainingSessionStorage();
        LocalDate base = LocalDate.of(2025, 1, 1);
        int total = warmup + samples;
        double[] samplesMs = new double[samples];
        int lastId = -1;
        LocalDate lastDate = null;

        for (int i = 0; i < total; i++) {
            LocalDate date = base.plusDays(i);
            TrainingSession session = new TrainingSession(date, "bench-write-" + i);
            List<TrainingSet> sets = new ArrayList<>();
            for (int k = 0; k < setsPerSession; k++) {
                TrainingSet set = new TrainingSet(100 + (k % 5) * 2.5, 5);
                set.setRpe(8.0);
                set.setRir(2.0);
                set.setRestSeconds(90);
                if (k == setsPerSession - 1) {
                    set.setFailed(true);
                }
                sets.add(set);
            }
            session.addRecord(new TrainingRecord(squat, sets, 8.0, 0.0));

            long t0 = System.nanoTime();
            int id = storage.saveSession(plan, session);
            long t1 = System.nanoTime();
            if (id <= 0) {
                throw new IllegalStateException("write: saveSession 返回 -1，样本 " + i);
            }
            if (i >= warmup) {
                samplesMs[i - warmup] = (t1 - t0) / 1_000_000.0;
            }
            lastId = id;
            lastDate = date;
        }

        Counts counts = counts();
        long expectedSessions = total;
        long expectedRecords = total;
        long expectedSets = (long) total * setsPerSession;
        boolean countsOk = counts.sessions == expectedSessions
                && counts.records == expectedRecords
                && counts.sets == expectedSets;

        TrainingSession loaded = storage.loadSession(plan, lastDate);
        boolean readbackOk = loaded != null && loaded.getRecords().size() == 1
                && loaded.getRecords().get(0).getSets().size() == setsPerSession;
        if (readbackOk) {
            TrainingSet first = loaded.getRecords().get(0).getSets().get(0);
            TrainingSet last = loaded.getRecords().get(0).getSets().get(setsPerSession - 1);
            readbackOk = Double.compare(first.getWeight(), 100.0) == 0
                    && first.getReps() == 5
                    && first.getRpe() != null && Double.compare(first.getRpe(), 8.0) == 0
                    && first.getRir() != null && Double.compare(first.getRir(), 2.0) == 0
                    && first.getRestSeconds() == 90
                    && last.isFailed();
        }

        Map<String, Object> json = new LinkedHashMap<>();
        json.put("mode", "write");
        json.put("n", samples);
        json.put("warmup", warmup);
        json.put("setsPerSession", setsPerSession);
        json.put("samplesMs", samplesMs);
        json.put("expectedSessions", expectedSessions);
        json.put("expectedSets", expectedSets);
        json.put("actualSessions", counts.sessions);
        json.put("actualSets", counts.sets);
        json.put("countsOk", countsOk);
        json.put("readbackOk", readbackOk);
        json.put("lastSessionId", lastId);
        json.put("dbBytes", dbSize());
        printJson(json);
        if (!countsOk || !readbackOk) {
            throw new IllegalStateException("write: 写入/回读校验失败");
        }
    }

    // ---------------------------------------------------------------- stats

    /** 采样核心统计：TrendAnalyzer.e1rmTrends + toMarkdown + SmartCoachService.generateWeeklySummary。 */
    private static void stats(String[] args) throws Exception {
        int samples = intArg(args, 1, 30);
        int warmup = intArg(args, 2, 3);
        int sessionCount = intArg(args, 3, 500);
        int setsPerSession = intArg(args, 4, 9);
        if (samples < 1 || warmup < 0 || sessionCount < 1 || setsPerSession < 3
                || setsPerSession % 3 != 0) {
            throw new IllegalArgumentException("stats 参数非法");
        }
        int setsPerExercise = setsPerSession / 3;

        TrainingPlan plan = new TrainingPlan("M1-Bench-Stats");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        Exercise row = new Exercise("划船", MuscleGroup.BACK, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        plan.addExercise(bench);
        plan.addExercise(row);
        LocalDate base = LocalDate.of(2024, 1, 1);
        for (int s = 0; s < sessionCount; s++) {
            TrainingSession session = new TrainingSession(base.plusDays(s));
            for (int e = 0; e < 3; e++) {
                Exercise exercise = e == 0 ? squat : (e == 1 ? bench : row);
                List<TrainingSet> sets = new ArrayList<>();
                for (int k = 0; k < setsPerExercise; k++) {
                    sets.add(new TrainingSet(80 + (s % 20), 8));
                }
                session.addRecord(new TrainingRecord(exercise, sets, 8.0, 0.0));
            }
            plan.addSession(session);
        }

        VolumeCalculator volumeCalculator = new VolumeCalculator();
        IntensityCalculator intensityCalculator = new IntensityCalculator();
        FatigueEstimator fatigueEstimator = new FatigueEstimator();
        InjuryRiskAnalyzer injuryRiskAnalyzer = new InjuryRiskAnalyzer(
                volumeCalculator, intensityCalculator, fatigueEstimator);
        SmartCoachService coach = new SmartCoachService(
                new PlanScoringService(volumeCalculator, intensityCalculator, fatigueEstimator,
                        injuryRiskAnalyzer),
                new ProgressAnalyzer(intensityCalculator, fatigueEstimator),
                fatigueEstimator,
                injuryRiskAnalyzer);

        int total = warmup + samples;
        double[] totalMs = new double[samples];
        double[] e1rmMs = new double[samples];
        double[] markdownMs = new double[samples];
        double[] weeklyMs = new double[samples];
        int exerciseTrendCount = -1;
        for (int i = 0; i < total; i++) {
            long t0 = System.nanoTime();
            Map<String, List<TrendAnalyzer.E1rmPoint>> trends = TrendAnalyzer.e1rmTrends(plan);
            long t1 = System.nanoTime();
            String markdown = TrendAnalyzer.toMarkdown(plan);
            long t2 = System.nanoTime();
            String weekly = coach.generateWeeklySummary(plan);
            long t3 = System.nanoTime();
            if (trends == null || markdown == null || weekly == null || weekly.isEmpty()) {
                throw new IllegalStateException("stats: 返回值为空");
            }
            exerciseTrendCount = trends.size();
            if (i >= warmup) {
                e1rmMs[i - warmup] = (t1 - t0) / 1_000_000.0;
                markdownMs[i - warmup] = (t2 - t1) / 1_000_000.0;
                weeklyMs[i - warmup] = (t3 - t2) / 1_000_000.0;
                totalMs[i - warmup] = (t3 - t0) / 1_000_000.0;
            }
        }

        Map<String, Object> json = new LinkedHashMap<>();
        json.put("mode", "stats");
        json.put("n", samples);
        json.put("warmup", warmup);
        json.put("sessionCount", sessionCount);
        json.put("setsPerSession", setsPerSession);
        json.put("totalSets", (long) sessionCount * setsPerSession);
        json.put("exerciseTrendCount", exerciseTrendCount);
        json.put("samplesMs", totalMs);
        json.put("e1rmMs", e1rmMs);
        json.put("markdownMs", markdownMs);
        json.put("weeklySummaryMs", weeklyMs);
        printJson(json);
    }

    // ---------------------------------------------------------------- helpers

    private static int intArg(String[] args, int index, int defaultValue) {
        if (args.length <= index) {
            return defaultValue;
        }
        return Integer.parseInt(args[index].trim());
    }

    private static final class Counts {
        long sessions;
        long records;
        long sets;
    }

    private static Counts counts() throws Exception {
        Counts counts = new Counts();
        try (Connection conn = Database.getConnection();
             Statement stmt = conn.createStatement()) {
            counts.sessions = scalar(stmt, "SELECT COUNT(*) FROM training_session");
            counts.records = scalar(stmt, "SELECT COUNT(*) FROM training_record");
            counts.sets = scalar(stmt, "SELECT COUNT(*) FROM training_set");
        }
        return counts;
    }

    private static long scalar(Statement stmt, String sql) throws Exception {
        try (ResultSet rs = stmt.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    private static long dbSize() {
        try {
            Path db = Paths.get(System.getProperty("fitnessanalyzer.dataDir")).resolve("fitness_analyzer.db");
            return Files.isRegularFile(db) ? Files.size(db) : -1L;
        } catch (Exception e) {
            return -1L;
        }
    }

    /** 输出单行 JSON；非 ASCII 转义，保证在任何控制台编码下都能被 PowerShell 解析。 */
    private static void printJson(Map<String, Object> json) {
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        boolean first = true;
        for (Map.Entry<String, Object> entry : json.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(escape(entry.getKey())).append('"').append(':');
            appendValue(sb, entry.getValue());
        }
        sb.append('}');
        // 首尾加标记行，PowerShell 只取 PROBE_JSON 开头的行
        System.out.println("PROBE_JSON " + sb);
        System.out.flush();
    }

    private static void appendValue(StringBuilder sb, Object value) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof String s) {
            sb.append('"').append(escape(s)).append('"');
        } else if (value instanceof Boolean b) {
            sb.append(b);
        } else if (value instanceof Double d) {
            sb.append(Double.isFinite(d) ? String.format(Locale.ROOT, "%.3f", d) : "null");
        } else if (value instanceof double[] arr) {
            sb.append('[');
            for (int i = 0; i < arr.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(Double.isFinite(arr[i]) ? String.format(Locale.ROOT, "%.3f", arr[i]) : "null");
            }
            sb.append(']');
        } else {
            sb.append(value);
        }
    }

    private static String escape(String text) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c >= 0x20 && c < 0x7F) {
                sb.append(c);
            } else {
                sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            }
        }
        return sb.toString();
    }
}
