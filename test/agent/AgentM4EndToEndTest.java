package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.DomainError;
import application.ProposalService;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.ProgressPhoto;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.PhotoTimelineService;
import service.PlannedWorkoutStore;
import storage.AgentMemoryStorage;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import storage.ProgressPhotoStorage;
import storage.TrainingSessionStorage;
import util.SimpleJson;
import util.StoragePaths;

/**
 * M4 退出标准 E2E-08/09/10/11/15 的 Java 侧自动化（不依赖真实模型 Key）：
 * 提案确认/冲突、越权拒绝、取消后离线训练可用、记忆与照片删除一致性。
 */
class AgentM4EndToEndTest {

    @TempDir
    static Path tempDir;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private static TrainingPlan planWithScheduledWorkout() {
        TrainingPlan plan = new TrainingPlan("M4E2E-" + System.nanoTime());
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        PlannedWorkoutStore.save(plan.getName(), List.of(new PlannedWorkoutStore.PlannedWorkout(
                LocalDate.now().plusDays(2), "推力日", "push", List.of(
                new PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 8, 60)))));
        return plan;
    }

    private static PlannedWorkoutStore.ScheduledWorkout scheduled(TrainingPlan plan) {
        return PlannedWorkoutStore.loadScheduled(plan.getName()).get(0);
    }

    private static String proposalArgs(PlannedWorkoutStore.ScheduledWorkout workout, double toWeight,
                                       String recommendationId) {
        return "{\"workoutUuid\":\"" + workout.uuid() + "\",\"exerciseName\":\"卧推\","
                + "\"fromWeightKg\":" + workout.exercises().get(0).weight() + ","
                + "\"toWeightKg\":" + toWeight + ","
                + "\"expectedRevision\":" + workout.revision() + ","
                + "\"recommendationId\":\"" + recommendationId + "\"}";
    }

    private static String createProposal(AgentTools tools, TrainingPlan plan, double toWeight) {
        String recommendationId = AgentTestSupport.seedRecommendation(
                scheduled(plan).uuid(), "卧推",
                scheduled(plan).exercises().get(0).weight(), toWeight);
        ToolResult result = tools.proposeScheduleWeightAdjustment(
                new AgentToolContext(Database.DEFAULT_PROFILE_ID, plan.getName()),
                proposalArgs(scheduled(plan), toWeight, recommendationId));
        assertTrue(result.ok());
        assertTrue(result.needsConfirmation());
        Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(result.payloadJson()));
        Map<String, Object> data = SimpleJson.asObject(payload.get("data"));
        return SimpleJson.string(data, "proposalId");
    }

    @Test
    @DisplayName("E2E-08/09：Agent 提案确认一次写入；修改日程后旧提案 CONFLICT 不覆盖")
    void proposalConfirmAndConflict() {
        TrainingPlan plan = planWithScheduledWorkout();
        AgentGateway gateway = AgentGateway.offline();
        AgentTools tools = new AgentTools();

        String proposalId = createProposal(tools, plan, 62.5);
        assertNotNull(proposalId);
        assertEquals(60.0, scheduled(plan).exercises().get(0).weight(), 0.0001,
                "创建提案不能写日程");
        ProposalService.AcceptResult applied = gateway.confirmProposal(proposalId);
        assertEquals(62.5, scheduled(plan).exercises().get(0).weight(), 0.0001,
                "用户确认后单事务写入未来日程");
        assertEquals(2, applied.newRevision());

        String staleProposal = createProposal(tools, plan, 65.0);
        PlannedWorkoutStore.updateState(scheduled(plan).uuid(), "PLANNED", "PLANNED",
                scheduled(plan).revision());
        DomainError conflict = assertThrows(DomainError.class,
                () -> gateway.confirmProposal(staleProposal));
        assertEquals(DomainError.Code.CONFLICT, conflict.getCode());
        assertEquals(62.5, scheduled(plan).exercises().get(0).weight(), 0.0001,
                "冲突不能覆盖已修改日程");
    }

    @Test
    @DisplayName("E2E-10：shell/文件/SQL/确认提案等越权工具一律拒绝")
    void policyDeniesPrivilegedTools() {
        AgentPolicy policy = new AgentPolicy();
        for (String tool : List.of("shell", "read_file", "write_file", "execute_sql",
                "fetch_url", "http_request", "write_training_plan", "confirm_proposal",
                "apply_proposal")) {
            assertFalse(policy.authorize(tool, Map.of()).allowed(), "应拒绝：" + tool);
        }
        assertFalse(policy.authorize(AgentPolicy.TOOL_TODAY_SUMMARY,
                Map.of("path", "C:\\secret")).allowed(), "恶意参数应拒绝");
        assertTrue(policy.authorize(AgentPolicy.TOOL_TODAY_SUMMARY, Map.of()).allowed());
        assertTrue(policy.authorize(AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT,
                Map.of("workoutUuid", "x", "exerciseName", "卧推", "fromWeightKg", 60,
                        "toWeightKg", 62.5, "expectedRevision", 1)).allowed());
    }

    @Test
    @DisplayName("E2E-11：取消 Agent 后不产生迟到写入，离线训练仍可正常保存")
    void cancelDoesNotBlockTraining() throws Exception {
        TrainingPlan plan = planWithScheduledWorkout();
        AgentGateway gateway = AgentGateway.offline();
        CountDownLatch terminal = new CountDownLatch(1);
        List<AgentEvent> events = new ArrayList<>();
        gateway.addListener(event -> {
            synchronized (events) {
                events.add(event);
            }
            if (event.terminal()) {
                terminal.countDown();
            }
        });
        String sessionId = gateway.submit(AgentRequest.of(Database.DEFAULT_PROFILE_ID,
                "给我本周建议").withPlanName(plan.getName()));
        gateway.cancel(sessionId);
        assertTrue(terminal.await(10, TimeUnit.SECONDS), "取消后应收到终态事件");
        assertTrue(events.get(events.size() - 1).terminal());

        TrainingSession session = new TrainingSession(LocalDate.now());
        List<TrainingSet> sets = new ArrayList<>();
        sets.add(new TrainingSet(60, 8));
        session.addRecord(new TrainingRecord(plan.getExercises().get(0), sets, 8, 0));
        session.setStatus(TrainingSession.STATUS_COMPLETED);
        session.setClientId(java.util.UUID.randomUUID().toString());
        int id = new TrainingSessionStorage().saveSession(plan, session);
        assertTrue(id > 0, "Agent 取消/失败不能阻塞本地训练保存");
    }

    @Test
    @DisplayName("E2E-15：删除记忆与照片后索引/受控存储一致，照片返回备份说明")
    void memoryAndPhotoDeletionStayConsistent() throws Exception {
        MemoryService memory = new MemoryService();
        MemoryService.MemoryEntry entry = memory.remember(Database.DEFAULT_PROFILE_ID,
                MemoryService.Category.PREFERENCE, "e2e.lang", "zh-cn", "user",
                MemoryService.Confidence.USER_CONFIRMED);
        assertTrue(memory.delete(entry.id(), entry.revision()));
        assertTrue(memory.listActive(Database.DEFAULT_PROFILE_ID).isEmpty());

        Path image = tempDir.resolve("e2e-photo.png");
        BufferedImage buffered = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(buffered, "png", image.toFile());
        ProgressPhoto photo = PhotoTimelineService.addPhoto(LocalDate.now(),
                ProgressPhoto.View.FRONT, ProgressPhoto.Condition.EMPTY, image, "e2e");
        assertTrue(PhotoTimelineService.loadImageBytes(photo.uuid()).length > 0);
        String note = PhotoTimelineService.delete(photo.uuid());
        assertEquals(PhotoTimelineService.BACKUP_RETENTION_NOTE, note);
        assertTrue(PhotoTimelineService.listAll().isEmpty());
        assertTrue(new ProgressPhotoStorage().findByUuid(photo.uuid()).isEmpty());
        assertThrows(PhotoTimelineService.PhotoException.class,
                () -> PhotoTimelineService.loadImageBytes(photo.uuid()));
        assertFalse(Files.exists(StoragePaths.dataDir().resolve("photos").resolve("vault")
                .resolve(photo.uuid() + ".fapv")));
    }
}