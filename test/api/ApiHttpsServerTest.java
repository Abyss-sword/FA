package api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import model.BodyMeasurement;
import model.DietEntry;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import application.planning.PlanSnapshotCodec;
import service.PlannedWorkoutStore;
import storage.Database;
import java.sql.Connection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.BodyDataStorage;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import storage.DietStorage;
import storage.TrainingSessionStorage;
import util.SimpleJson;
import util.StoragePaths;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** M5-1：真实 HTTPS 握手、手机证书信任模拟、配对、授权、撤销与隐私边界。 */
class ApiHttpsServerTest {

    @TempDir
    Path tempDir;

    private Path dataDir;
    private Path keyStore;
    private Path certificate;
    private ApiServer server;
    private HttpClient client;

    @BeforeEach
    void setUp() throws Exception {
        dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        seedData();
        keyStore = tempDir.resolve("api.p12");
        certificate = tempDir.resolve("api.cer");
        generateCertificate();
        ApiConfig config = new ApiConfig("127.0.0.1", 0, keyStore,
                "changeit".toCharArray(), "changeit".toCharArray(), List.of(),
                Duration.ofMinutes(5), Duration.ofHours(1), 5, 30);
        server = ApiServer.start(config);
        client = clientTrusting(certificate);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (server != null) server.close();
        Database.resetForTesting();
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Thread.sleep(150);
    }

    @Test
    @DisplayName("HTTPS 健康检查、配对、只读查询、撤销与隐私白名单")
    void httpsPairReadRevokeAndPrivacy() throws Exception {
        HttpResponse<String> health = get("/api/v1/health", null);
        assertEquals(200, health.statusCode());

        HttpResponse<String> unauthorized = get("/api/v1/today", null);
        assertEquals(401, unauthorized.statusCode(), "未携带令牌必须拒绝");

        String code = server.pairing().start().code();
        HttpResponse<String> paired = post("/api/v1/pair",
                "{\"code\":\"" + code + "\",\"deviceName\":\"Pixel\"}", null);
        assertEquals(200, paired.statusCode(), paired.body());
        Map<String, Object> pair = SimpleJson.asObject(SimpleJson.parse(paired.body()));
        String token = SimpleJson.string(pair, "token");
        Map<String, Object> device = SimpleJson.asObject(pair.get("device"));
        String deviceId = SimpleJson.string(device, "id");
        assertTrue(token != null && token.length() > 20);

        HttpResponse<String> today = get("/api/v1/today", token);
        assertEquals(200, today.statusCode(), today.body());
        assertFalse(today.body().contains("SecretFood"), "饮食响应不得泄露食物名/原始记录");
        assertTrue(today.body().contains("entryCount"));

        HttpResponse<String> workouts = get("/api/v1/workouts?from=" + LocalDate.now().minusDays(2)
                + "&to=" + LocalDate.now(), token);
        assertEquals(200, workouts.statusCode(), workouts.body());
        assertFalse(workouts.body().contains("private note"), "不得返回自由文本备注");

        HttpResponse<String> tooLong = get("/api/v1/workouts?from=2020-01-01&to=2026-11-30", token);
        assertEquals(400, tooLong.statusCode(), "超过历史窗口必须 400");

        HttpResponse<String> plan = get("/api/v1/training/plan", token);
        assertEquals(200, plan.statusCode(), plan.body());
        assertTrue(plan.body().contains("Bench Press"));

        HttpResponse<String> prescription = get("/api/v1/training/prescription?date="
                + LocalDate.now().plusDays(1), token);
        assertEquals(200, prescription.statusCode(), prescription.body());
        assertTrue(prescription.body().contains("workoutId"));
        assertTrue(prescription.body().contains("exerciseId\":\"ex-"));
        assertTrue(prescription.body().contains("planVersionId\":\"plan-v1\""));
        assertTrue(prescription.body().contains("lastPerformance"));

        HttpResponse<String> mobile = get("/mobile/", null);
        assertEquals(200, mobile.statusCode());
        assertTrue(mobile.body().contains("app.js"));
        assertTrue(mobile.headers().firstValue("Content-Security-Policy").orElse("").contains("connect-src 'self'"));
        HttpResponse<String> script = get("/mobile/app.js", null);
        assertEquals(200, script.statusCode());
        assertTrue(script.headers().firstValue("Content-Type").orElse("").contains("javascript"));
        HttpResponse<String> worker = get("/mobile/sw.js", null);
        assertEquals(200, worker.statusCode());
        assertTrue(worker.headers().firstValue("Cache-Control").orElse("").contains("no-cache"));

        String clientId = java.util.UUID.randomUUID().toString();
        String writeBody = "{\"clientId\":\"" + clientId + "\",\"revision\":1,\"date\":\""
                + LocalDate.now().minusDays(1) + "\",\"exercises\":[{\"name\":\"Bench Press\","
                + "\"sets\":[{\"weightKg\":60,\"reps\":8,\"completed\":true,"
                + "\"clientId\":\"set-write-1\",\"uuid\":\"set-write-1\",\"revision\":1}]}]}";
        HttpResponse<String> applied = post("/api/v1/training/sessions", writeBody, token);
        assertEquals(201, applied.statusCode(), applied.body());
        assertTrue(applied.body().contains("APPLIED"));
        HttpResponse<String> replay = post("/api/v1/training/sessions", writeBody, token);
        assertEquals(200, replay.statusCode(), replay.body());
        assertTrue(replay.body().contains("ALREADY_APPLIED"));
        HttpResponse<String> revisionConflict = post("/api/v1/training/sessions",
                writeBody.replace("\"revision\":1", "\"revision\":2"), token);
        assertEquals(409, revisionConflict.statusCode(), revisionConflict.body());
        assertTrue(revisionConflict.body().contains("REVISION_CONFLICT"));
        String otherClient = java.util.UUID.randomUUID().toString();
        String otherBody = writeBody.replace(clientId, otherClient)
                .replace("set-write-1", "set-write-" + otherClient);
        HttpResponse<String> otherApplied = post("/api/v1/training/sessions", otherBody, token);
        assertEquals(201, otherApplied.statusCode(), otherApplied.body());
        assertTrue(otherApplied.body().contains("APPLIED"),
                "同日期不同 clientId 是两次独立训练，必须各自新增，不得判日期冲突");
        HttpResponse<String> profile = get("/api/v1/profile", token);
        assertEquals(200, profile.statusCode());
        assertFalse(profile.body().contains("ageYears"), "不返回年龄");
        assertFalse(profile.body().contains("medical"), "不返回医疗标记");

        HttpResponse<String> revoked = delete("/api/v1/devices/" + deviceId, token);
        assertEquals(204, revoked.statusCode());
        assertEquals(401, get("/api/v1/today", token).statusCode(), "撤销后令牌必须失效");

        assertFalse(Files.readString(server.devices().file()).contains(token), "令牌明文不得落盘");
    }

    @Test
    @DisplayName("自签名证书只有被手机信任后才接受；默认信任库拒绝")
    void certificateTrustIsExplicit() throws Exception {
        HttpResponse<String> trusted = get("/api/v1/health", null);
        assertEquals(200, trusted.statusCode());

        HttpClient defaultClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        assertThrows(Exception.class, () -> defaultClient.send(HttpRequest.newBuilder(
                URI.create("https://127.0.0.1:" + server.port() + "/api/v1/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString()), "未导入证书的客户端必须握手失败");
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("https://127.0.0.1:" + server.port() + path)).GET();
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("https://127.0.0.1:" + server.port() + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> delete(String path, String token) throws Exception {
        return client.send(HttpRequest.newBuilder(
                URI.create("https://127.0.0.1:" + server.port() + path))
                .header("Authorization", "Bearer " + token).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpClient clientTrusting(Path certificate) throws Exception {
        Path trustStore = certificate.resolveSibling("trust.p12");
        run("keytool", "-importcert", "-noprompt", "-alias", "api", "-file",
                certificate.toString(), "-keystore", trustStore.toString(), "-storetype", "PKCS12",
                "-storepass", "changeit");
        KeyStore trust = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(trustStore)) {
            trust.load(input, "changeit".toCharArray());
        }
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(trust);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, factory.getTrustManagers(), new java.security.SecureRandom());
        return HttpClient.newBuilder().sslContext(context).connectTimeout(Duration.ofSeconds(5)).build();
    }

    private void generateCertificate() throws Exception {
        run("keytool", "-genkeypair", "-alias", "api", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "2", "-dname", "CN=localhost", "-storetype", "PKCS12",
                "-keystore", keyStore.toString(), "-storepass", "changeit", "-keypass", "changeit",
                "-ext", "SAN=IP:127.0.0.1,DNS:localhost");
        run("keytool", "-exportcert", "-alias", "api", "-keystore", keyStore.toString(),
                "-storepass", "changeit", "-file", certificate.toString());
    }

    private static void run(String tool, String... args) throws Exception {
        String exe = tool + (System.getProperty("os.name", "").toLowerCase().contains("win") ? ".exe" : "");
        Path binary = Path.of(System.getProperty("java.home"), "bin", exe);
        java.util.List<String> command = new java.util.ArrayList<>();
        command.add(binary.toString());
        for (String arg : args) command.add(arg);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), "keytool 失败：" + output);
    }

    private void seedData() {
        TrainingPlan plan = new TrainingPlan("API Plan");
        Exercise bench = new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        List<PlanSnapshotCodec.SetPrescription> plannedSets = List.of(
                new PlanSnapshotCodec.SetPrescription(60.0, 8, null, null, 120, false, false));
        PlanSnapshotCodec.ExercisePrescription exercisePrescription = new PlanSnapshotCodec.ExercisePrescription(
                "Bench Press", "CHEST", "WEIGHTED", plannedSets);
        PlanSnapshotCodec.WorkoutPrescription workoutPrescription = new PlanSnapshotCodec.WorkoutPrescription(
                "plan-v1", plan.getName(), "Push Day", "chest", "linear", List.of(exercisePrescription));
        String prescription = PlanSnapshotCodec.encodeWorkout(workoutPrescription);
        Database.inTransaction(connection -> PlannedWorkoutStore.insertScheduled(connection,
                new PlannedWorkoutStore.NewScheduledWorkout(plan.getName(), LocalDate.now().plusDays(1),
                        "Push Day", "chest", "plan-v1", prescription, List.of(), "PLANNED")),
                "seed scheduled workout");
        TrainingSession session = new TrainingSession(LocalDate.now());
        session.addRecord(new TrainingRecord(bench, List.of(new TrainingSet(60, 8), new TrainingSet(62.5, 6)), 8, 0));
        new TrainingSessionStorage().saveSession(plan, session);
        new DietStorage().addEntry(DietEntry.newEntry(LocalDate.now(), "Breakfast", "SecretFood",
                500, 30, 50, 15));
        BodyMeasurement body = new BodyMeasurement(LocalDate.now());
        body.setWeight(70.5);
        new BodyDataStorage().saveBodyData(body);
    }
}
