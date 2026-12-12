package e2e.support;

import application.TrainingApplicationService;
import application.identity.AccountIdentity;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceBootstrap;
import application.identity.WorkspaceContext;
import application.identity.WorkspaceRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import model.BodyMeasurement;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import service.PhotoVault;
import service.PhotoVaultKeyStore;
import storage.AgentMemoryStorage;
import storage.BodyDataStorage;
import storage.Database;
import storage.ProposalStorage;
import storage.TrainingSessionStorage;
import storage.identity.IdentityDatabase;
import util.StoragePaths;

/**
 * 3.4-A 本地双工作区夹具：真实 WorkspaceBootstrap/WorkspaceRegistry + 临时数据根目录，
 * 只写临时目录，绝不触碰真实 %APPDATA%。用于证明云账号切换不影响本地工作区数据边界。
 */
public final class LocalWorkspaceFixture implements AutoCloseable {

    public static final String PLAN_NAME = "E2E Plan";
    private static final LocalDate DATE = LocalDate.of(2026, 11, 6);

    public final Path root;
    public final WorkspaceRegistry registry;
    public final LocalWorkspace workspaceA;
    public final LocalWorkspace workspaceB;
    private final Path photoA;
    private final Path photoB;

    private LocalWorkspaceFixture(Path tempDir) {
        this.root = tempDir.resolve("root").toAbsolutePath().normalize();
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, root.toString());
        resetRuntime();
        IdentityDatabase identity = new IdentityDatabase(root.resolve("identity.db"));
        identity.initialize();
        this.registry = new WorkspaceRegistry(identity, root);
        AccountIdentity account = registry.createLocalAccount("E2E 本地用户");
        this.workspaceA = WorkspaceBootstrap.createDefaultWorkspace(registry, account, "工作区 A");
        this.workspaceB = WorkspaceBootstrap.createDefaultWorkspace(registry, account, "工作区 B");
        seed(workspaceA, "A");
        activate(workspaceA);
        seed(workspaceB, "B");
        activate(workspaceA);
        this.photoA = workspaceA.directory().resolve("photos").resolve("vault").resolve("photo-A.fapv");
        this.photoB = workspaceB.directory().resolve("photos").resolve("vault").resolve("photo-B.fapv");
    }

    public static LocalWorkspaceFixture create(Path tempDir) {
        return new LocalWorkspaceFixture(tempDir);
    }

    private void seed(LocalWorkspace workspace, String tag) {
        activate(workspace);
        TrainingPlan plan = new TrainingPlan(PLAN_NAME);
        Exercise exercise = new Exercise("深蹲-" + tag, MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(exercise);
        TrainingSession session = new TrainingSession(DATE);
        session.setClientId("session-" + tag);
        session.setUuid("session-uuid-" + tag);
        session.setStatus(TrainingSession.STATUS_COMPLETED);
        TrainingSet set = new TrainingSet("A".equals(tag) ? 100.0 : 60.0, 5);
        set.setClientId("set1-" + tag);
        session.addRecord(new TrainingRecord(exercise, List.of(set), 8, 0));
        plan.addSession(session);
        new TrainingApplicationService().finishSession(plan, session, null);

        BodyMeasurement body = new BodyMeasurement(DATE);
        body.setWeight("A".equals(tag) ? 70.5 : 80.5);
        new BodyDataStorage().saveBodyData(body);

        String now = "2026-11-06T12:00:00Z";
        new AgentMemoryStorage().insert(new AgentMemoryStorage.StoredMemory("mem-" + tag,
                Database.DEFAULT_PROFILE_ID, "preference", "equipment", "记忆-" + tag,
                "USER_CONFIRMED", "HIGH", now, now, null, 1L));
        new ProposalStorage().save(new ProposalStorage.StoredProposal("prop-" + tag,
                Database.DEFAULT_PROFILE_ID, "A".equals(tag) ? "ADD_SET" : "REMOVE_SET", "{}",
                "hash-" + tag, null, ProposalStorage.STATE_DRAFT, now, null, null, null, null));
        new TrainingApplicationService().saveDraft("draft-" + tag, PLAN_NAME,
                "{\"tag\":\"" + tag + "\"}");

        Path photo = PhotoVault.newPhotoPath("photo-" + tag);
        PhotoVault.encryptBytes(("photo-" + tag).getBytes(StandardCharsets.UTF_8), photo);
    }

    /** 激活工作区并让业务库指向它（等价于一次安全重启后的启动）。 */
    public void activate(LocalWorkspace workspace) {
        WorkspaceBootstrap.activate(registry, workspace, null, WorkspaceContext.MODE_LOCAL);
        Database.resetForTesting();
        Database.initialize();
        registry.updateBusinessSchemaVersion(workspace.id(), Database.getSchemaVersion());
        registry.markWorkspaceVerified(workspace.id(), Database.getSchemaVersion());
    }

    public TrainingSession readTraining(String tag) {
        return new TrainingSessionStorage().loadSessionByClientId(PLAN_NAME, "session-" + tag);
    }

    public boolean trainingExistsInCurrentWorkspace(String tag) {
        return readTraining(tag) != null;
    }

    public String readPhoto(String tag) {
        Path path = "A".equals(tag) ? photoA : photoB;
        return new String(PhotoVault.decryptToBytes(path), StandardCharsets.UTF_8);
    }

    public boolean photoFileExists(String tag) {
        return java.nio.file.Files.isRegularFile("A".equals(tag) ? photoA : photoB);
    }

    public String readMemory(String tag) {
        return new AgentMemoryStorage().list(Database.DEFAULT_PROFILE_ID, null, false, 50).stream()
                .filter(memory -> memory.id().equals("mem-" + tag)).map(AgentMemoryStorage.StoredMemory::value)
                .findFirst().orElse(null);
    }

    public String readProposalKind(String tag) {
        return new ProposalStorage().find("prop-" + tag).map(ProposalStorage.StoredProposal::kind).orElse(null);
    }

    public String readDraftTag(String tag) {
        TrainingApplicationService.SessionDraft draft = new TrainingApplicationService().loadDraft("draft-" + tag);
        return draft == null ? null : draft.payloadJson();
    }

    public Path databasePath() {
        return StoragePaths.dbPath();
    }

    @Override
    public void close() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        resetRuntime();
    }

    private static void resetRuntime() {
        WorkspaceContext.clearForTesting();
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        PhotoVaultKeyStore.resetForTesting();
    }
}
