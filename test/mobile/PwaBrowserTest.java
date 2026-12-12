package mobile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import api.ApiConfig;
import api.ApiServer;
import application.planning.PlanSnapshotCodec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import service.PlannedWorkoutStore;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import util.StoragePaths;

/** C1：浏览器级 PWA 自动化（Chrome CDP + 真实 HTTPS API），默认跳过。 */
@Tag("browser")
@EnabledIfEnvironmentVariable(named = "PWA_BROWSER_TEST", matches = "1")
class PwaBrowserTest {

    @TempDir
    Path tempDir;

    private ApiServer server;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();

        TrainingPlan plan = new TrainingPlan("Browser Plan");
        plan.addExercise(new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        List<PlanSnapshotCodec.SetPrescription> sets = List.of(
                new PlanSnapshotCodec.SetPrescription(60.0, 8, null, null, 30, false, false),
                new PlanSnapshotCodec.SetPrescription(60.0, 8, null, null, 30, false, false));
        PlanSnapshotCodec.ExercisePrescription exercise = new PlanSnapshotCodec.ExercisePrescription(
                "Bench Press", "CHEST", "WEIGHTED", sets);
        String prescription = PlanSnapshotCodec.encodeWorkout(new PlanSnapshotCodec.WorkoutPrescription(
                "browser-v1", plan.getName(), "Browser Day", "chest", "linear", List.of(exercise)));
        Database.inTransaction(connection -> PlannedWorkoutStore.insertScheduled(connection,
                new PlannedWorkoutStore.NewScheduledWorkout(plan.getName(), LocalDate.now(),
                        "Browser Day", "chest", "browser-v1", prescription, List.of(), "PLANNED")),
                "seed browser workout");

        Path keyStore = tempDir.resolve("api.p12");
        String keytool = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase().contains("win") ? "keytool.exe" : "keytool")
                .toString();
        Process keytoolProcess = new ProcessBuilder(keytool, "-genkeypair", "-alias", "api",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost",
                "-storetype", "PKCS12", "-keystore", keyStore.toString(), "-storepass", "changeit",
                "-keypass", "changeit", "-ext", "SAN=IP:127.0.0.1,DNS:localhost")
                .redirectErrorStream(true).start();
        String toolOutput = new String(keytoolProcess.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, keytoolProcess.waitFor(), toolOutput);
        ApiConfig config = new ApiConfig("127.0.0.1", 0, keyStore, "changeit".toCharArray(),
                "changeit".toCharArray(), List.of(), java.time.Duration.ofMinutes(5),
                java.time.Duration.ofHours(1), 5, 30);
        server = ApiServer.start(config);
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.close();
        Database.resetForTesting();
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    @DisplayName("Chrome CDP：配对/处方/草稿恢复/完成/Outbox 同步/离线壳")
    void browserScenario() throws Exception {
        String code = server.pairing().start().code();
        String chrome = System.getenv().getOrDefault("PWA_CHROME",
                "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe");
        Path out = tempDir.resolve("browser-result.json");
        Path log = tempDir.resolve("browser.log");
        ProcessBuilder builder = new ProcessBuilder("node", "scripts/mobile/pwa-browser-test.mjs");
        Map<String, String> env = builder.environment();
        env.put("PWA_BASE", "https://127.0.0.1:" + server.port());
        env.put("PWA_PAIR_CODE", code);
        env.put("PWA_CHROME", chrome);
        env.put("PWA_PROFILE", tempDir.resolve("chrome-profile").toString());
        env.put("PWA_OUT", out.toString());
        env.put("PWA_CDP_PORT", String.valueOf(9500 + (int) (Math.random() * 300)));
        builder.redirectErrorStream(true);
        builder.redirectOutput(log.toFile());
        Process process = builder.start();
        assertTrue(process.waitFor(120, TimeUnit.SECONDS), "browser test timeout");
        String logText = Files.exists(log) ? Files.readString(log) : "";
        Path failureEvidence = Path.of("target", "pwa-browser-evidence");
        Files.createDirectories(failureEvidence);
        if (Files.exists(out)) Files.copy(out, failureEvidence.resolve("result.json"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        if (Files.exists(log)) Files.copy(log, failureEvidence.resolve("browser.log"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertEquals(0, process.exitValue(), "browser test failed: " + logText);
        assertTrue(Files.isRegularFile(out), "missing browser result");
        String result = Files.readString(out);
        assertTrue(result.contains("\"ok\": true"), result);
        assertTrue(result.contains("draft_recovered_after_reload"), result);
        assertTrue(result.contains("server_sessions"), result);
        Path evidence = Path.of("target", "pwa-browser-evidence");
        Files.createDirectories(evidence);
        Files.copy(out, evidence.resolve("result.json"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.copy(log, evidence.resolve("browser.log"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }
}
