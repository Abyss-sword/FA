package service;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import storage.TrainingSessionStorage;
import util.StoragePaths;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkoutImportServiceTest {

    private static final String STRONG_HEADER =
            "Date,Workout Name,Duration,Exercise Name,Set Order,Weight,Reps,RPE\n";

    @Test
    void importsStrongCsv() throws Exception {
        String csv = "Date,Workout Name,Duration,Exercise Name,Set Order,Weight,Reps,RPE\n"
                + "2026-03-01 10:00:00,Upper,60min,Bench Press,1,80,8,8\n"
                + "2026-03-01 10:00:00,Upper,60min,Bench Press,2,85,6,9\n"
                + "2026-03-03 18:00:00,Lower,50min,Squat,1,100,5,8\n"
                + "bad-date,Upper,,Broken,1,0,0,\n";
        File file = File.createTempFile("strong", ".csv");
        file.deleteOnExit();
        Files.writeString(file.toPath(), csv);

        TrainingPlan plan = new TrainingPlan("导入测试");
        WorkoutImportService.ImportResult result =
                WorkoutImportService.importCsv(plan, file, false);

        assertEquals(2, result.sessions(), "应导入 2 个训练日");
        assertEquals(3, result.records(), "应导入 3 组有效记录");
        assertTrue(result.skipped() >= 1, "非法行应被跳过");
        assertEquals(2, plan.getSessions().size());
        assertTrue(plan.getSessionByDate(java.time.LocalDate.of(2026, 3, 1)).getRecords().size() == 1);
        assertEquals(2, plan.getSessionByDate(java.time.LocalDate.of(2026, 3, 1))
                .getRecords().get(0).getSets().size());
        assertEquals("Bench Press", plan.getSessionByDate(java.time.LocalDate.of(2026, 3, 1))
                .getRecords().get(0).getExercise().getName());
    }

    @Test
    void importsHevyCsv() throws Exception {
        String csv = "\"title\",\"start_time\",\"exercise_title\",\"set_index\",\"weight_kg\",\"reps\",\"rpe\"\n"
                + "\"Push\",\"2026-04-01 09:00:00\",\"Overhead Press\",1,40,10,8\n"
                + "\"Push\",\"2026-04-01 09:00:00\",\"Overhead Press\",2,42.5,8,9\n";
        File file = File.createTempFile("hevy", ".csv");
        file.deleteOnExit();
        Files.writeString(file.toPath(), csv);

        TrainingPlan plan = new TrainingPlan("Hevy导入");
        WorkoutImportService.ImportResult result =
                WorkoutImportService.importCsv(plan, file, false);

        assertEquals(1, result.sessions());
        assertEquals(2, result.records());
        assertEquals(1, plan.getSessions().get(0).getRecords().size());
        assertEquals(40, plan.getSessions().get(0).getRecords().get(0).getSets().get(0).getWeight());
    }

    @Test
    void rejectsUnknownFormat() throws Exception {
        File file = File.createTempFile("unknown", ".csv");
        file.deleteOnExit();
        Files.writeString(file.toPath(), "foo,bar\n1,2\n");
        TrainingPlan plan = new TrainingPlan("x");
        boolean threw = false;
        try {
            WorkoutImportService.importCsv(plan, file);
        } catch (Exception e) {
            threw = true;
        }
        assertTrue(threw);
    }

    @Test
    void importDoesNotTouchSameDayProfessionalSession() throws Exception {
        LocalDate date = LocalDate.of(2026, 3, 1);
        File file = tempCsv("strong-professional", STRONG_HEADER
                + "2026-03-01 10:00:00,Upper,60min,Bench Press,1,80,8,8\n"
                + "2026-03-01 10:00:00,Upper,60min,Bench Press,2,85,6,9\n");

        TrainingPlan plan = new TrainingPlan("导入隔离测试");
        Exercise bench = new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        TrainingSession professional = new TrainingSession(date, "专业干预");
        professional.setClientId("professional-session-1");
        professional.setSourceWorkoutUuid("workout-uuid-1");
        professional.setSourcePrescriptionRevision(3);
        professional.setSourcePlannedDate(date.minusDays(1));
        professional.addRecord(new TrainingRecord(bench,
                List.of(new TrainingSet(100, 5), new TrainingSet(105, 3)), 8.0, 0.0));
        plan.addSession(professional);

        WorkoutImportService.ImportResult result =
                WorkoutImportService.importCsv(plan, file, false);

        assertEquals(1, result.sessions(), "按日期分组计数不变");
        assertEquals(2, result.records(), "records 仍为文件有效组数");
        // 专业干预会话保持原样：来源、记录数、组数、标题都不被导入数据污染。
        assertEquals(1, professional.getRecords().size(), "专业会话记录数不应变化");
        assertEquals(2, professional.getRecords().get(0).getSets().size(), "专业会话组数不应变化");
        assertEquals("workout-uuid-1", professional.getSourceWorkoutUuid());
        assertEquals(3, professional.getSourcePrescriptionRevision());
        assertEquals(date.minusDays(1), professional.getSourcePlannedDate());
        assertEquals("专业干预", professional.getTitle());
        // 同日出现独立的导入会话：确定性 clientId、空标题、无来源绑定。
        assertEquals(2, plan.getSessions().size(), "同日导入会话必须独立存在");
        String clientId = expectedImportClientId(file, date);
        TrainingSession imported = plan.findSessionByClientId(clientId);
        assertNotNull(imported, "导入会话应使用确定性 clientId");
        assertEquals("", imported.getTitle(), "导入会话 title 保持空字符串");
        assertNull(imported.getSourceWorkoutUuid(), "导入会话不得绑定日程来源");
        assertEquals(0, imported.getSourcePrescriptionRevision(), "导入会话不得伪造处方 revision");
        assertNull(imported.getSourcePlannedDate(), "导入会话不得伪造计划日期");
        assertEquals(1, imported.getRecords().size());
        assertEquals(2, imported.getRecords().get(0).getSets().size());
        assertEquals(80, imported.getRecords().get(0).getSets().get(0).getWeight());
    }

    @Test
    void importDoesNotMergeSameDayFreeSession() throws Exception {
        LocalDate date = LocalDate.of(2026, 3, 1);
        File file = tempCsv("strong-free", STRONG_HEADER
                + "2026-03-01 10:00:00,Upper,60min,Bench Press,1,80,8,8\n");

        TrainingPlan plan = new TrainingPlan("自由会话隔离测试");
        Exercise bench = new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        TrainingSession free = new TrainingSession(date, "自由训练");
        free.setClientId("free-session-1");
        free.addRecord(new TrainingRecord(bench, List.of(new TrainingSet(60, 10)), 8.0, 0.0));
        plan.addSession(free);

        WorkoutImportService.importCsv(plan, file, false);

        assertEquals(1, free.getRecords().size(), "同日自由会话不应被导入合并");
        assertEquals(2, plan.getSessions().size(), "同日导入会话必须独立存在");
        TrainingSession imported = plan.findSessionByClientId(expectedImportClientId(file, date));
        assertNotNull(imported);
        assertEquals(1, imported.getRecords().size());
        assertNull(imported.getSourceWorkoutUuid());
    }

    @Test
    void repeatedImportIsIdempotentInMemory() throws Exception {
        File file = tempCsv("strong-repeat", STRONG_HEADER
                + "2026-03-01 10:00:00,Upper,60min,Bench Press,1,80,8,8\n"
                + "2026-03-01 10:00:00,Upper,60min,Bench Press,2,85,6,9\n"
                + "2026-03-03 18:00:00,Lower,50min,Squat,1,100,5,8\n");

        TrainingPlan plan = new TrainingPlan("重复导入测试");
        WorkoutImportService.ImportResult first = WorkoutImportService.importCsv(plan, file, false);
        int sessionsAfterFirst = plan.getSessions().size();
        int recordsAfterFirst = totalRecords(plan);

        WorkoutImportService.ImportResult second = WorkoutImportService.importCsv(plan, file, false);

        assertEquals(2, first.sessions());
        assertEquals(2, second.sessions(), "重复导入仍按日期分组计数，不代表新增会话");
        assertEquals(3, second.records(), "records 仍为文件有效组数（非本次新增）");
        assertEquals(2, sessionsAfterFirst);
        assertEquals(2, recordsAfterFirst, "两条导入记录（按动作分组）");
        assertEquals(sessionsAfterFirst, plan.getSessions().size(), "重复导入不得新增会话");
        assertEquals(recordsAfterFirst, totalRecords(plan), "重复导入不得新增记录");
        for (TrainingSession session : plan.getSessions()) {
            assertNotNull(session.getClientId(), "导入会话应有稳定 clientId");
            assertNull(session.getSourceWorkoutUuid(), "导入会话不得伪造来源");
        }
    }

    @Test
    void persistedImportIsolatesProfessionalSessionAndIsIdempotent(@TempDir Path tempDir) throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        try {
            Database.initialize();
            LocalDate date = LocalDate.of(2026, 5, 1);
            File file = tempCsv("strong-persist", STRONG_HEADER
                    + "2026-05-01 09:00:00,Import,45min,Bench Press,1,70,10,8\n"
                    + "2026-05-01 09:00:00,Import,45min,Bench Press,2,75,8,9\n");

            TrainingPlan plan = new TrainingPlan("导入持久化隔离");
            Exercise bench = new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
            plan.addExercise(bench);
            TrainingSessionStorage storage = new TrainingSessionStorage();
            TrainingSession professional = new TrainingSession(date, "专业干预");
            professional.setClientId("professional-session-1");
            professional.setSourceWorkoutUuid("workout-uuid-1");
            professional.setSourcePrescriptionRevision(4);
            professional.setSourcePlannedDate(date.minusDays(1));
            professional.addRecord(new TrainingRecord(bench,
                    List.of(new TrainingSet(100, 5), new TrainingSet(105, 3)), 8.0, 0.0));
            storage.saveSessionIdempotent(plan, professional);

            String importClientId = expectedImportClientId(file, date);
            WorkoutImportService.ImportResult first = WorkoutImportService.importCsv(plan, file, true);

            assertEquals(1, first.sessions());
            assertEquals(2, first.records());
            // 数据库里同日两条独立会话：专业干预 + 导入，互不合并。
            assertEquals(2, storage.loadSessions(plan, date).size(), "同日专业会话与导入会话必须各存一条");
            TrainingSession storedProfessional = storage.loadSessionByClientId(plan,
                    "professional-session-1");
            assertNotNull(storedProfessional);
            assertEquals("专业干预", storedProfessional.getTitle());
            assertEquals("workout-uuid-1", storedProfessional.getSourceWorkoutUuid());
            assertEquals(4, storedProfessional.getSourcePrescriptionRevision());
            assertEquals(date.minusDays(1), storedProfessional.getSourcePlannedDate());
            assertEquals(1, storedProfessional.getRecords().size(), "专业会话记录数不应变化");
            assertEquals(2, storedProfessional.getRecords().get(0).getSets().size(), "专业会话组数不应变化");
            TrainingSession storedImport = storage.loadSessionByClientId(plan, importClientId);
            assertNotNull(storedImport, "导入会话应按确定性 clientId 独立落库");
            assertEquals("", storedImport.getTitle());
            assertNull(storedImport.getSourceWorkoutUuid());
            assertEquals(0, storedImport.getSourcePrescriptionRevision());
            assertNull(storedImport.getSourcePlannedDate());
            assertEquals(1, storedImport.getRecords().size());
            assertEquals(2, storedImport.getRecords().get(0).getSets().size());

            // 同一 CSV 连续导入第二次：内存与数据库都不新增会话/记录。
            int inMemorySessions = plan.getSessions().size();
            WorkoutImportService.ImportResult second = WorkoutImportService.importCsv(plan, file, true);
            assertEquals(1, second.sessions());
            assertEquals(inMemorySessions, plan.getSessions().size(), "重复导入不得新增内存会话");
            assertEquals(2, storage.loadSessions(plan, date).size(), "重复导入不得新增数据库会话");
            TrainingSession reStored = storage.loadSessionByClientId(plan, importClientId);
            assertNotNull(reStored);
            assertEquals(1, reStored.getRecords().size(), "重复导入不得新增记录");
            assertEquals(2, reStored.getRecords().get(0).getSets().size(), "重复导入不得新增组");
            TrainingSession reProfessional = storage.loadSessionByClientId(plan,
                    "professional-session-1");
            assertNotNull(reProfessional);
            assertEquals(1, reProfessional.getRecords().size(), "专业会话记录数保持不变");
        } finally {
            Database.resetForTesting();
            System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
            StoragePaths.resetForTesting();
        }
    }

    /** 与 WorkoutImportService 约定一致的确定性导入身份：import-<文件 SHA-256>-<日期>。 */
    private static String expectedImportClientId(File file, LocalDate date) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file.toPath()));
        return "import-" + HexFormat.of().formatHex(hash) + "-" + date;
    }

    private static int totalRecords(TrainingPlan plan) {
        int total = 0;
        for (TrainingSession session : plan.getSessions()) {
            total += session.getRecords().size();
        }
        return total;
    }

    private static File tempCsv(String prefix, String csv) throws Exception {
        File file = File.createTempFile(prefix, ".csv");
        file.deleteOnExit();
        Files.writeString(file.toPath(), csv);
        return file;
    }
}